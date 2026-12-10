package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LimitsTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY, NAME VARCHAR(20))");
    db.source("INSERT INTO CUSTOMER VALUES (1, 'a')");
    db.target("INSERT INTO CUSTOMER VALUES (1, 'a')", "INSERT INTO CUSTOMER VALUES (2, 'b')");
    db.target("INSERT INTO CUSTOMER VALUES (3, 'c')");
  }

  @AfterEach
  void close() {
    db.close();
  }

  private void tables(String limits) {
    db.tables("tables:\n  - name: CUSTOMER\n    delete: true\n" + limits);
  }

  @Test
  void deletesOverTheLimitFailBeforeAnythingIsWritten() {
    // Spec: README.md > Tables file (limits), DEC-028
    // Given
    tables("    limits:\n      deletes: 1\n");
    db.preHook("INSERT INTO CUSTOMER VALUES (50, 'hook');");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("CUSTOMER", "2 delete(s) exceed the limit of 1");
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER ORDER BY ID")).containsExactly("1", "2", "3");
  }

  @Test
  void changesWithinTheLimitAreApplied() {
    // Spec: README.md > Tables file (limits)
    // Given
    tables("    limits:\n      deletes: 2\n      inserts: 0\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).containsExactly("1");
  }

  @Test
  void percentageIsOfTheLargerSideAndBothLimitsMustHold() {
    // Spec: README.md > Tables file (limits): base is max(source, target) rows
    // Given: 2 deletes of 3 rows is 66%
    tables("    limits:\n      deletes: {max: 10, percent: 50}\n");

    // When
    CliRun refused = db.sync();
    tables("    limits:\n      deletes: {max: 10, percent: 67}\n");
    CliRun applied = db.sync();

    // Then
    assertThat(refused.exitCode()).isEqualTo(1);
    assertThat(refused.err()).contains("50% of 3 row(s)");
    assertThat(applied.exitCode()).as(applied.err()).isZero();
  }

  @Test
  void aLimitOnOneKindDoesNotCheckTheOthers() {
    // Spec: README.md > Tables file (limits): a kind without a limit is not checked
    // Given
    tables("    limits:\n      inserts: 0\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
  }

  @Test
  void protectedEnvironmentDefaultsApplyAndATableCanOverrideThem() {
    // Spec: README.md > Protected environments (default limits)
    // Given
    db.environment("protected: true\nlimits:\n  deletes: 1\n");
    tables("");

    // When
    CliRun refused = db.sync("--confirm", "qa");
    tables("    limits:\n      deletes: unlimited\n");
    CliRun applied = db.sync("--confirm", "qa");

    // Then
    assertThat(refused.exitCode()).isEqualTo(1);
    assertThat(refused.err()).contains("exceed the limit of 1");
    assertThat(applied.exitCode()).as(applied.err()).isZero();
  }

  @Test
  void limitsInAnEnvironmentThatIsNotProtectedFail() {
    // Spec: README.md > Protected environments (limits need protected: true)
    // Given
    db.environment("limits:\n  deletes: 1\n");
    tables("");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("protected: true");
  }

  @Test
  void preflightFalseSkipsTheCheckAndSaysSo() {
    // Spec: README.md > Job configuration (preflight)
    // Given
    tables("    limits:\n      deletes: 1\n");
    db.job("version: 1\npreflight: false\ntransfers:\n  - source: SRC\n    target: TGT\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("Limits not checked");
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).containsExactly("1");
  }

  @Test
  void diffDoesNotCheckLimits() {
    // Spec: README.md > Tables file (limits): they guard writes
    // Given
    tables("    limits:\n      deletes: 0\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
  }

  @Test
  void invalidLimitsFailTheTablesFile() {
    // Spec: README.md > Tables file (unknown fields fail)
    for (String bad :
        new String[] {
          "      deletes: -1\n",
          "      deletes: lots\n",
          "      deletes: 150%\n",
          "      delete: 1\n",
          "      deletes: {maximum: 1}\n"
        }) {
      // Given
      tables("    limits:\n" + bad);

      // When
      CliRun run = db.sync();

      // Then
      assertThat(run.exitCode()).as(bad).isEqualTo(1);
      assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).as(bad).hasSize(3);
    }
  }
}
