package cl.etimo.conciliumdb.integration.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contract: README.md > "Validation" on a disposable PostgreSQL: columns are described from the
 * catalog, domains resolved to their underlying type. Opt-in: {@code mvn test
 * -Ppostgresql-integration} (needs Docker).
 */
@Tag("postgresql_integration")
class PostgresqlDescribeTest {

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
  void aDomainOverADomainResolvesToItsUnderlyingTypeAndModifier() throws SQLException {
    // Spec: README.md > Validation (types read from the dictionary, domains by their base type)
    // Given domain stacks over integer, numeric(12,2) and varchar(5)
    try (Statement statement = connection.createStatement()) {
      statement.execute("CREATE DOMAIN base_id AS integer");
      statement.execute("CREATE DOMAIN wrapped_id AS base_id");
      statement.execute("CREATE DOMAIN money_amount AS numeric(12,2)");
      statement.execute("CREATE DOMAIN wrapped_amount AS money_amount CHECK (VALUE >= 0)");
      statement.execute("CREATE DOMAIN short_code AS varchar(5)");
      statement.execute("CREATE DOMAIN wrapped_code AS short_code");
      statement.execute(
          "CREATE TABLE domains (id wrapped_id PRIMARY KEY, amount wrapped_amount,"
              + " code wrapped_code, plain varchar(3), total numeric(4,1))");
    }
    // When
    TableDescription table =
        new PostgresqlEngine().describe(connection, null, "domains").orElseThrow();
    // Then
    TableDescription.Column id = table.column("id").orElseThrow();
    assertThat(id.type().family()).isEqualTo(TypeFamily.EXACT_NUMBER);
    assertThat(id.keyUnsupported()).isNull();
    ColumnType amount = table.column("amount").orElseThrow().type();
    assertThat(amount.family()).isEqualTo(TypeFamily.EXACT_NUMBER);
    assertThat(amount.digits()).isEqualTo(12);
    assertThat(amount.scale()).isEqualTo(2);
    ColumnType code = table.column("code").orElseThrow().type();
    assertThat(code.family()).isEqualTo(TypeFamily.TEXT);
    assertThat(code.maxLength()).isEqualTo(5);
    assertThat(table.column("plain").orElseThrow().type().maxLength()).isEqualTo(3);
    ColumnType total = table.column("total").orElseThrow().type();
    assertThat(total.digits()).isEqualTo(4);
    assertThat(total.scale()).isEqualTo(1);
    assertThat(table.primaryKey()).containsExactly("id");
  }
}
