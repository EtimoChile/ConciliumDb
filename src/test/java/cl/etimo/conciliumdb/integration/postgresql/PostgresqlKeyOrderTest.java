package cl.etimo.conciliumdb.integration.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import cl.etimo.conciliumdb.integration.KeyOrderFixture;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contract: README.md > "Key order" on a disposable PostgreSQL (UTF8): the ordered read returns
 * keys in the canonical order. Opt-in: {@code mvn test -Ppostgresql-integration} (needs Docker).
 */
@Tag("postgresql_integration")
class PostgresqlKeyOrderTest {

  private static final Map<String, String> TYPES =
      Map.of(
          "KO_TEXT", "text",
          "KO_NUMBER", "numeric",
          "KO_BINARY", "bytea",
          "KO_INSTANT", "timestamptz(6)");

  private static PostgreSQLContainer database;
  private static Connection connection;

  @BeforeAll
  static void start() throws SQLException {
    database = new PostgreSQLContainer("postgres:17-alpine");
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
    // Spec: README.md > Key order (PostgreSQL: COLLATE "C", numbers, unsigned bytes, instants)
    PostgresqlEngine engine = new PostgresqlEngine();
    for (Map.Entry<String, List<Object>> table : KeyOrderFixture.tables().entrySet()) {
      // Given a table whose key values sort differently under other collations
      TableDescription.Column key =
          KeyOrderFixture.create(
              engine,
              connection,
              table.getKey(),
              "integer",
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
}
