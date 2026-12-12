package cl.etimo.conciliumdb.integration.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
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

/**
 * Contract: README.md > "Key order" on a disposable Oracle (AL32UTF8): the ordered read returns
 * keys in the canonical order. Opt-in: {@code mvn test -Poracle-integration} (needs Docker).
 */
@Tag("oracle_integration")
class OracleKeyOrderTest {

  private static final Map<String, String> TYPES =
      Map.of(
          "KO_TEXT", "VARCHAR2(40 CHAR)",
          "KO_NUMBER", "NUMBER",
          "KO_BINARY", "RAW(4)",
          "KO_INSTANT", "TIMESTAMP(6) WITH TIME ZONE");

  private static OracleContainer database;
  private static Connection connection;

  @BeforeAll
  static void start() throws SQLException {
    // the database takes about two minutes to open on a modest machine
    database =
        new OracleContainer("gvenzl/oracle-free:23-slim-faststart");
    database.withStartupTimeout(Duration.ofMinutes(5));
    database.start();
    connection =
        DriverManager.getConnection(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
  }

  @AfterAll
  static void stop() throws SQLException {
    if (connection != null) {
      connection.close();
    }
    if (database != null) {
      database.stop();
    }
  }

  @Test
  void theOrderedReadReturnsEveryKeyFamilyInTheCanonicalOrder() throws SQLException {
    // Spec: README.md > Key order (Oracle: binary NLSSORT, numbers, unsigned bytes, UTC instants)
    OracleEngine engine = new OracleEngine();
    for (Map.Entry<String, List<Object>> table : KeyOrderFixture.tables().entrySet()) {
      // Given a table whose key values sort differently under linguistic sorts
      TableDescription.Column key =
          KeyOrderFixture.create(
              engine,
              connection,
              table.getKey(),
              "NUMBER(10)",
              TYPES.get(table.getKey()),
              table.getValue());
      // When
      List<Object> keys = KeyOrderFixture.readOrdered(engine, connection, table.getKey(), key);
      // Then
      KeyOrderFixture.check(engine, key, table.getKey(), keys);
      assertThat(KeyOrderFixture.same(keys, KeyOrderFixture.sorted(engine, key, table.getValue())))
          .as(table.getKey())
          .isTrue();
    }
  }

  @Test
  void theOrderIsTheSameUnderALinguisticSessionSort() throws SQLException {
    // Spec: README.md > Key order (never the session's NLS_SORT)
    // Given a session sorting linguistically and case-insensitively
    OracleEngine engine = new OracleEngine();
    try (var statement = connection.createStatement()) {
      statement.execute("ALTER SESSION SET NLS_SORT = 'SPANISH_M_CI'");
      statement.execute("ALTER SESSION SET NLS_COMP = 'LINGUISTIC'");
    }
    TableDescription.Column key =
        KeyOrderFixture.create(
            engine,
            connection,
            "KO_TEXT_NLS",
            "NUMBER(10)",
            "VARCHAR2(40 CHAR)",
            KeyOrderFixture.TEXT);
    // When
    List<Object> keys = KeyOrderFixture.readOrdered(engine, connection, "KO_TEXT_NLS", key);
    // Then
    KeyOrderFixture.check(engine, key, "KO_TEXT_NLS", keys);
  }
}
