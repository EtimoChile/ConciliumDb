package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiffCommandTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY, NAME VARCHAR(50))");
    db.tables("tables:\n  - name: CUSTOMER\n    delete: true\n");
  }

  @AfterEach
  void close() {
    db.close();
  }

  @Test
  void differencesAreCountedAndExitIsTwoWithoutWritingOrRunningHooks() {
    // Spec: README.md > cdb-diff
    // Given
    db.source("INSERT INTO CUSTOMER VALUES (1, 'Alicia'), (2, 'Bruno'), (3, 'Carla')");
    db.target("INSERT INTO CUSTOMER VALUES (2, 'Bruno'), (3, 'Old'), (4, 'Dario')");
    db.preHook("DELETE FROM CUSTOMER;");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
    assertThat(run.out())
        .contains(
            "CUSTOMER: 3 source, 3 target: 1 to insert, 1 to update, 1 to delete, 1 unchanged")
        .contains("Transfer SRC (qa) -> TGT (qa) 1 of 1: 1 table(s), 3 difference(s) in ")
        .doesNotContain("Alicia", "Carla", "Dario");
    assertThat(db.targetRows("SELECT ID, NAME FROM CUSTOMER ORDER BY ID"))
        .containsExactly("2|Bruno", "3|Old", "4|Dario");
  }

  @Test
  void tablesInSyncExitWithZero() {
    // Spec: README.md > cdb-diff (exit codes)
    // Given
    db.both("INSERT INTO CUSTOMER VALUES (1, 'Alicia'), (2, NULL)");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("2 unchanged");
  }

  @Test
  void aMissingTargetTableFailsNamingIt() {
    // Spec: README.md > Validation
    // Given
    db.target("DROP TABLE CUSTOMER");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("CUSTOMER", "does not exist on the target");
  }

  @Test
  void aSourceColumnWithoutATargetColumnFailsBeforeAnyRowIsRead() {
    // Spec: README.md > Validation
    // Given
    db.source("ALTER TABLE CUSTOMER ADD COLUMN EMAIL VARCHAR(50)");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("CUSTOMER", "EMAIL");
    assertThat(run.out()).doesNotContain("source,");
  }

  @Test
  void targetOnlyColumnsAreListedAndExcludedColumnsIgnored() {
    // Spec: README.md > Validation, Tables file (exclude)
    // Given
    db.source("ALTER TABLE CUSTOMER ADD COLUMN SECRET VARCHAR(50)");
    db.target("ALTER TABLE CUSTOMER ADD COLUMN LOADED_BY VARCHAR(50)");
    db.tables("tables:\n  - name: CUSTOMER\n    exclude: [SECRET]\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("CUSTOMER: target columns left untouched: LOADED_BY");
  }

  @Test
  void aTableWithoutAPrimaryKeyNeedsADeclaredKey() {
    // Spec: README.md > Validation
    // Given
    db.both("CREATE TABLE NOTE (CODE VARCHAR(10), BODY VARCHAR(10))");
    db.tables("tables:\n  - name: NOTE\n");

    // When
    CliRun without = db.diff();
    db.tables("tables:\n  - name: NOTE\n    key: [CODE]\n");
    CliRun with = db.diff();

    // Then
    assertThat(without.exitCode()).isEqualTo(1);
    assertThat(without.err()).contains("NOTE", "key");
    assertThat(with.exitCode()).as(with.err()).isZero();
  }

  @Test
  void aMisspelledFieldOfTheTablesFileFails() {
    // Spec: README.md > Tables file
    // Given
    db.tables("tables:\n  - name: CUSTOMER\n    targetwhere: ID > 0\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("targetwhere");
  }

  @Test
  void whereLimitsBothSides() {
    // Spec: README.md > Tables file (targetWhere defaults to where)
    // Given
    db.source("INSERT INTO CUSTOMER VALUES (1, 'a'), (100, 'b')");
    db.target("INSERT INTO CUSTOMER VALUES (200, 'outside')");
    db.tables("tables:\n  - name: CUSTOMER\n    where: ID < 100\n    delete: true\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.out())
        .contains("1 source, 0 target: 1 to insert, 0 to update, 0 to delete, 0 unchanged");
  }
}
