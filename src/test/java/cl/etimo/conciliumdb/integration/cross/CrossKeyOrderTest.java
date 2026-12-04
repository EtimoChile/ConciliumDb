package cl.etimo.conciliumdb.integration.cross;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import cl.etimo.conciliumdb.integration.KeyOrderFixture;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contract: README.md > "Key order" across engines: Oracle and PostgreSQL read the same keys in the
 * same order, which each side's comparator accepts, in both directions. Opt-in: {@code mvn test
 * -Pcross-engine-integration} (needs Docker).
 */
@Tag("cross_engine_integration")
class CrossKeyOrderTest {

  private static final Map<String, String> ORACLE_TYPES =
      Map.of(
          "KO_TEXT", "VARCHAR2(40 CHAR)",
          "KO_NUMBER", "NUMBER",
          "KO_BINARY", "RAW(4)",
          "KO_INSTANT", "TIMESTAMP(6) WITH TIME ZONE");

  private static final Map<String, String> POSTGRESQL_TYPES =
      Map.of(
          "KO_TEXT", "text",
          "KO_NUMBER", "numeric",
          "KO_BINARY", "bytea",
          "KO_INSTANT", "timestamptz(6)");

  private static OracleContainer oracle;
  private static PostgreSQLContainer postgresql;
  private static Connection oracleConnection;
  private static Connection postgresqlConnection;

  @BeforeAll
  static void start() throws SQLException {
    // the database takes about two minutes to open on a modest machine
    oracle =
        new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
            .withStartupTimeout(Duration.ofMinutes(5));
    postgresql = new PostgreSQLContainer("postgres:17-alpine");
    oracle.start();
    postgresql.start();
    oracleConnection =
        DriverManager.getConnection(
            oracle.getJdbcUrl(), oracle.getUsername(), oracle.getPassword());
    postgresqlConnection =
        DriverManager.getConnection(
            postgresql.getJdbcUrl(), postgresql.getUsername(), postgresql.getPassword());
  }

  @AfterAll
  static void stop() throws SQLException {
    for (Connection connection : new Connection[] {oracleConnection, postgresqlConnection}) {
      if (connection != null) {
        connection.close();
      }
    }
    if (oracle != null) {
      oracle.stop();
    }
    if (postgresql != null) {
      postgresql.stop();
    }
  }

  @Test
  void bothEnginesReadTheSameKeysInTheSameOrderInBothDirections() throws SQLException {
    // Spec: README.md > Key order (one canonical order for every pair of engines)
    DatabaseEngine oracleEngine = new OracleEngine();
    DatabaseEngine postgresqlEngine = new PostgresqlEngine();
    for (Map.Entry<String, List<Object>> table : KeyOrderFixture.tables().entrySet()) {
      // Given the same key values in a table of each engine
      TableDescription.Column oracleKey =
          KeyOrderFixture.create(
              oracleEngine,
              oracleConnection,
              table.getKey(),
              "NUMBER(10)",
              ORACLE_TYPES.get(table.getKey()),
              table.getValue());
      TableDescription.Column postgresqlKey =
          KeyOrderFixture.create(
              postgresqlEngine,
              postgresqlConnection,
              table.getKey(),
              "integer",
              POSTGRESQL_TYPES.get(table.getKey()),
              table.getValue());
      // When
      List<Object> fromOracle =
          KeyOrderFixture.readOrdered(oracleEngine, oracleConnection, table.getKey(), oracleKey);
      List<Object> fromPostgresql =
          KeyOrderFixture.readOrdered(
              postgresqlEngine, postgresqlConnection, table.getKey(), postgresqlKey);
      // Then: the same sequence, accepted by the other side's comparator as merge target
      assertThat(KeyOrderFixture.same(fromOracle, fromPostgresql)).as(table.getKey()).isTrue();
      KeyOrderFixture.check(postgresqlEngine, postgresqlKey, table.getKey(), fromOracle);
      KeyOrderFixture.check(oracleEngine, oracleKey, table.getKey(), fromPostgresql);
    }
  }
}
