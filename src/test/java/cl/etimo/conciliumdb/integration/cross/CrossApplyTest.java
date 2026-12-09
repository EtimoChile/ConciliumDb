package cl.etimo.conciliumdb.integration.cross;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.integration.ApplyFixture;
import java.nio.file.Path;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract: README.md > "Applying changes" between Oracle and PostgreSQL, in both directions.
 * Opt-in: {@code mvn test -Pcross-engine-integration} (needs Docker).
 */
@Tag("cross_engine_integration")
class CrossApplyTest {

  @TempDir static Path dir;

  private static void execute(CrossDatabases.Database database, String... statements)
      throws SQLException {
    try (Statement statement = database.connection().createStatement()) {
      for (String sql : statements) {
        statement.execute(sql);
      }
    }
  }

  @Test
  void anOracleTableIsAppliedToPostgresqlAndThenHasNoDifferences() throws SQLException {
    // Spec: README.md > Applying changes, Names
    // Given
    execute(
        CrossDatabases.oracle(),
        "CREATE TABLE XA_OP (ID NUMBER(10), CODE VARCHAR2(10), AT DATE, BODY CLOB, BIN BLOB,"
            + " PRIMARY KEY (ID, CODE))",
        "INSERT INTO XA_OP VALUES (1, 'a', DATE '2024-02-29', RPAD('x', 4000, 'x'),"
            + " HEXTORAW('00FF'))",
        "INSERT INTO XA_OP VALUES (2, 'b', NULL, NULL, NULL)");
    execute(
        CrossDatabases.postgresql(),
        "CREATE TABLE xa_op (id integer, code varchar(10), at timestamp, body text, bin bytea,"
            + " PRIMARY KEY (id, code))",
        "INSERT INTO xa_op VALUES (2, 'b', '2000-01-01', 'old', NULL), (3, 'c', NULL, NULL, NULL)");
    ApplyFixture job =
        new ApplyFixture(dir, CrossDatabases.oracleServer(), CrossDatabases.postgresqlServer())
            .tables("target:\n  nameCase: lower\ntables:\n  - name: XA_OP\n    delete: true\n");

    // When
    ApplyFixture.Run sync = job.sync();
    ApplyFixture.Run diff = job.diff();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(sync.out()).contains("1 inserted, 1 updated, 1 deleted");
    assertThat(diff.exitCode()).as(diff.out() + diff.err()).isZero();
  }

  @Test
  void aPostgresqlTableIsAppliedToOracleAndThenHasNoDifferences() throws SQLException {
    // Spec: README.md > Applying changes, Names
    // Given
    execute(
        CrossDatabases.postgresql(),
        "CREATE TABLE xa_po (id integer, code varchar(10), at timestamp, body text, bin bytea,"
            + " PRIMARY KEY (id, code))",
        "INSERT INTO xa_po VALUES (1, 'a', '2024-02-29 10:00:00', repeat('x', 40000), '\\x00ff'),"
            + " (2, 'b', NULL, NULL, NULL)");
    execute(
        CrossDatabases.oracle(),
        "CREATE TABLE XA_PO (ID NUMBER(10), CODE VARCHAR2(10), AT TIMESTAMP, BODY CLOB, BIN BLOB,"
            + " PRIMARY KEY (ID, CODE))",
        "INSERT INTO XA_PO VALUES (2, 'b', DATE '2000-01-01', 'old', NULL)",
        "INSERT INTO XA_PO VALUES (3, 'c', NULL, NULL, NULL)");
    ApplyFixture job =
        new ApplyFixture(dir, CrossDatabases.postgresqlServer(), CrossDatabases.oracleServer())
            .tables("target:\n  nameCase: upper\ntables:\n  - name: xa_po\n    delete: true\n");

    // When
    ApplyFixture.Run sync = job.sync();
    ApplyFixture.Run diff = job.diff();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(sync.out()).contains("1 inserted, 1 updated, 1 deleted");
    assertThat(diff.exitCode()).as(diff.out() + diff.err()).isZero();
  }
}
