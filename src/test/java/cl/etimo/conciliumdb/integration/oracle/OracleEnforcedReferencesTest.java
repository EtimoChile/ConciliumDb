package cl.etimo.conciliumdb.integration.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testcontainers.oracle.OracleContainer;

/**
 * Contract: README.md > "Applying changes" on a disposable Oracle: only the enabled foreign keys
 * are reported, with their column pairs. Opt-in: {@code mvn test -Poracle-integration} (needs
 * Docker).
 */
@Tag("oracle_integration")
class OracleEnforcedReferencesTest {

  private static OracleContainer database;
  private static Connection connection;
  private static String schema;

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
    schema = database.getUsername().toUpperCase();
    try (Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE PARENT (A NUMBER, B NUMBER, PRIMARY KEY (A, B))");
      statement.execute(
          "CREATE TABLE PLAIN (X NUMBER, Y NUMBER, FOREIGN KEY (X, Y) REFERENCES PARENT)");
      statement.execute(
          "CREATE TABLE SWAPPED (P NUMBER, Q NUMBER,"
              + " FOREIGN KEY (Q, P) REFERENCES PARENT (A, B))");
      statement.execute(
          "CREATE TABLE CASCADING (A NUMBER, B NUMBER,"
              + " FOREIGN KEY (A, B) REFERENCES PARENT ON DELETE CASCADE)");
      statement.execute(
          "CREATE TABLE DISABLED (A NUMBER, B NUMBER,"
              + " CONSTRAINT DISABLED_FK FOREIGN KEY (A, B) REFERENCES PARENT)");
      statement.execute("CREATE TABLE TREE (ID NUMBER PRIMARY KEY, UP NUMBER REFERENCES TREE)");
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
    return new OracleEngine().enforcedReferences(connection, new StoredTable(schema, table));
  }

  private static Reference from(List<Reference> references, String child) {
    return references.stream()
        .filter(r -> r.child().name().equals(child))
        .findFirst()
        .orElseThrow();
  }

  @Test
  void everyEnabledKeyIsReportedWithItsColumnPairsAndItsDeleteRule() throws SQLException {
    // Spec: README.md > Applying changes (enforced foreign keys decide which deletes wait)
    // Given keys with the same columns, swapped columns and a cascading delete
    // When
    List<Reference> references = references("PARENT");
    // Then
    assertThat(references).extracting(r -> r.child().name()).contains("PLAIN", "SWAPPED");
    Reference plain = from(references, "PLAIN");
    assertThat(plain.child().schema()).isEqualTo(schema);
    assertThat(plain.cascade()).isFalse();
    assertThat(plain.columns()).containsExactly("X", "Y");
    assertThat(plain.referenced()).containsExactly("A", "B");
    Reference swapped = from(references, "SWAPPED");
    assertThat(swapped.columns()).containsExactly("Q", "P");
    assertThat(swapped.referenced()).containsExactly("A", "B");
    assertThat(from(references, "CASCADING").cascade()).isTrue();
  }

  @Test
  void aTableThatReferencesItselfIsItsOwnChild() throws SQLException {
    // Spec: README.md > Applying changes (a self-referencing table always waits)
    // When
    List<Reference> references = references("TREE");
    // Then
    assertThat(references).hasSize(1);
    assertThat(references.get(0).child()).isEqualTo(new StoredTable(schema, "TREE"));
  }

  @Test
  void aDisabledKeyIsLeftOut() throws SQLException {
    // Spec: README.md > Applying changes (only keys the database enforces count)
    try (Statement statement = connection.createStatement()) {
      // Given a disabled constraint
      statement.execute("ALTER TABLE DISABLED DISABLE CONSTRAINT DISABLED_FK");
      try {
        // When
        List<Reference> references = references("PARENT");
        // Then
        assertThat(references).extracting(r -> r.child().name()).doesNotContain("DISABLED");
      } finally {
        statement.execute("ALTER TABLE DISABLED ENABLE CONSTRAINT DISABLED_FK");
      }
    }
    assertThat(references("PARENT")).extracting(r -> r.child().name()).contains("DISABLED");
  }
}
