package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class HookVariablesTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY)");
    db.target("CREATE TABLE LOG (N INTEGER, T VARCHAR(40))");
    db.tables("tables:\n  - name: CUSTOMER\n");
    db.source("INSERT INTO CUSTOMER VALUES (41)");
  }

  @AfterEach
  void close() {
    db.close();
  }

  @Test
  void variablesAreBoundWrittenAsLiteralsAndIdentifiersInBothHooks() {
    // Spec: README.md > SQL hooks (hook variables, conditional statements)
    // Given
    db.preHook("-- cdb:set SELECT 'LOG' AS log_table, 'o''brien' AS who;\n");
    db.postHook(
        "-- cdb:set SELECT max(ID) AS max_id FROM CUSTOMER\n"
            + "INSERT INTO $${log_table} VALUES (:max_id, ${who});\n"
            + "-- cdb:skip-if SELECT 1 FROM LOG WHERE N = ${max_id}\n"
            + "INSERT INTO LOG VALUES (0, 'skipped');\n"
            + "-- cdb:run-if SELECT 1 FROM LOG WHERE N = :max_id\n"
            + "INSERT INTO LOG VALUES (1, 'ran');\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT N, T FROM LOG ORDER BY N"))
        .containsExactly("1|ran", "41|o'brien");
    assertThat(run.out())
        .contains("pre hook: set 2 variable(s)")
        .contains("post hook: 2 of 3 statement(s) run in ")
        .doesNotContain("brien");
  }

  @Test
  void anInvalidDirectiveFailsTheTransferBeforeItsPreHookRuns() {
    // Spec: README.md > SQL hooks (conditional statements)
    // Given
    db.preHook("INSERT INTO LOG VALUES (1, 'pre');");
    db.postHook("-- cdb:run-iff SELECT 1\nINSERT INTO LOG VALUES (2, 'post');");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("cdb:run-iff");
    assertThat(db.targetRows("SELECT N FROM LOG")).isEmpty();
  }

  @Test
  void aFailingStatementWithVariablesDoesNotRevealTheirValues() {
    // Spec: README.md > SQL hooks (variable values are never printed)
    // Given
    db.preHook(
        "-- cdb:set SELECT 'confidential' AS who\n"
            + "INSERT INTO LOG (N, T) VALUES (${who}, 'x');");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("pre hook statement 1 failed").doesNotContain("confidential");
  }

  @Test
  void anUndefinedVariableFails() {
    // Spec: README.md > SQL hooks (hook variables)
    // Given
    db.preHook("INSERT INTO LOG VALUES (:nope, 'x');");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("NOPE", "not defined");
  }
}
