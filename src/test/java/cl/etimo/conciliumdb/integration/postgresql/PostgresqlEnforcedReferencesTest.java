package cl.etimo.conciliumdb.integration.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contract: README.md > "Applying changes" on a disposable PostgreSQL: only the foreign keys whose
 * delete trigger fires in the session are reported, with their column pairs. Opt-in: {@code mvn
 * test -Ppostgresql-integration} (needs Docker).
 */
@Tag("postgresql_integration")
class PostgresqlEnforcedReferencesTest {

  private static PostgreSQLContainer database;
  private static Connection connection;

  @BeforeAll
  static void start() throws SQLException {
    database = new PostgreSQLContainer("postgres:17-alpine");
    database.start();
    connection =
        DriverManager.getConnection(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
    try (Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE parent (a integer, b integer, PRIMARY KEY (a, b))");
      statement.execute(
          "CREATE TABLE plain (x integer, y integer, FOREIGN KEY (x, y) REFERENCES parent)");
      statement.execute(
          "CREATE TABLE swapped (p integer, q integer,"
              + " FOREIGN KEY (q, p) REFERENCES parent (a, b))");
      statement.execute(
          "CREATE TABLE cascading (a integer, b integer,"
              + " FOREIGN KEY (a, b) REFERENCES parent ON DELETE CASCADE)");
      statement.execute("CREATE TABLE quiet_parent (id integer PRIMARY KEY)");
      statement.execute("CREATE TABLE quiet (id integer REFERENCES quiet_parent)");
      statement.execute("CREATE TABLE tree (id integer PRIMARY KEY, up integer REFERENCES tree)");
    }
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

  private static List<Reference> references(String table) throws SQLException {
    return new PostgresqlEngine().enforcedReferences(connection, new StoredTable("public", table));
  }

  private static Reference from(List<Reference> references, String child) {
    return references.stream()
        .filter(r -> r.child().name().equals(child))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void everyEnforcedKeyIsReportedWithItsColumnPairsAndItsDeleteRule() throws SQLException {
    // Spec: README.md > Applying changes (enforced foreign keys decide which deletes wait)
    // Given keys with the same columns, swapped columns and a cascading delete
    // When
    List<Reference> references = references("parent");
    // Then
    assertThat(references).extracting(r -> r.child().name()).contains("plain", "swapped");
    Reference plain = from(references, "plain");
    assertThat(plain.child().schema()).isEqualTo("public");
    assertThat(plain.cascade()).isFalse();
    assertThat(plain.columns()).containsExactly("x", "y");
    assertThat(plain.referenced()).containsExactly("a", "b");
    Reference swapped = from(references, "swapped");
    assertThat(swapped.columns()).containsExactly("q", "p");
    assertThat(swapped.referenced()).containsExactly("a", "b");
    assertThat(from(references, "cascading").cascade()).isTrue();
  }

  @Test
  void aTableThatReferencesItselfIsItsOwnChild() throws SQLException {
    // Spec: README.md > Applying changes (a self-referencing table always waits)
    // When
    List<Reference> references = references("tree");
    // Then
    assertThat(references).hasSize(1);
    assertThat(references.get(0).child()).isEqualTo(new StoredTable("public", "tree"));
  }

  @Test
  void aKeyWhoseTriggersAreDisabledOrDoNotFireInTheSessionIsLeftOut() throws SQLException {
    // Spec: README.md > Applying changes (only keys the database enforces count)
    // Given
    assertThat(references("quiet_parent")).hasSize(1);
    try (Statement statement = connection.createStatement()) {
      // When the triggers of the referenced table are disabled
      statement.execute("ALTER TABLE quiet_parent DISABLE TRIGGER ALL");
      try {
        // Then
        assertThat(references("quiet_parent")).isEmpty();
      } finally {
        statement.execute("ALTER TABLE quiet_parent ENABLE TRIGGER ALL");
      }
      assertThat(references("quiet_parent")).hasSize(1);
      // When the session does not fire ordinary triggers
      statement.execute("SET session_replication_role = replica");
      try {
        // Then
        assertThat(references("quiet_parent")).isEmpty();
      } finally {
        statement.execute("SET session_replication_role = DEFAULT");
      }
    }
    assertThat(references("quiet_parent")).hasSize(1);
  }
}
