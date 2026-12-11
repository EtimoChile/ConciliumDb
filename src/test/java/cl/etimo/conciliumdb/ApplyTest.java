package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ApplyTest {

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
  void theTargetEndsLikeTheSourceAcrossSeveralBatches() {
    // Spec: README.md > Applying changes (batches of 500)
    // Given
    db.source("INSERT INTO CUSTOMER SELECT X, 'n' || X FROM SYSTEM_RANGE(1, 1800)");
    db.target("INSERT INTO CUSTOMER SELECT X, 'old' FROM SYSTEM_RANGE(601, 3000)");

    // When
    CliRun run = db.sync();
    CliRun again = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out())
        .contains("1800 source, 2400 target: 600 inserted, 1200 updated, 1200 deleted, 0 unchanged")
        .contains("1 table(s), 3000 change(s) in ");
    assertThat(again.exitCode()).isZero();
  }

  @Test
  void childRowsAreDeletedBeforeTheirParents() {
    // Spec: README.md > Applying changes (deferred deletes in reverse table order)
    // Given
    db.both(
        "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY)",
        "CREATE TABLE CHILD (ID INTEGER PRIMARY KEY, PARENT_ID INTEGER REFERENCES PARENT)");
    db.target("INSERT INTO PARENT VALUES (1)", "INSERT INTO CHILD VALUES (10, 1)");
    db.tables("tables:\n  - name: PARENT\n    delete: true\n  - name: CHILD\n    delete: true\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT ID FROM PARENT")).isEmpty();
    assertThat(db.targetRows("SELECT ID FROM CHILD")).isEmpty();
  }

  @Test
  void deletesOfATableNoOtherTableReferencesRunWithItsMerge() {
    // Spec: README.md > Applying changes (only referenced tables defer their deletes)
    // Given
    db.both(
        "CREATE TABLE ALONE (ID INTEGER PRIMARY KEY)",
        "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY)",
        "CREATE TABLE CHILD (ID INTEGER PRIMARY KEY, PARENT_ID INTEGER REFERENCES PARENT)");
    db.target(
        "INSERT INTO ALONE VALUES (1)",
        "INSERT INTO PARENT VALUES (1)",
        "INSERT INTO CHILD VALUES (10, 1)");
    db.tables(
        "tables:\n  - name: ALONE\n    delete: true\n  - name: PARENT\n    delete: true\n"
            + "  - name: CHILD\n    delete: true\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    // only PARENT, which CHILD references, waits for the end of the transfer
    assertThat(run.out().indexOf("ALONE:")).isLessThan(run.out().indexOf("CHILD:"));
    assertThat(run.out().indexOf("CHILD:")).isLessThan(run.out().indexOf("PARENT:"));
    assertThat(db.targetRows("SELECT ID FROM ALONE")).isEmpty();
    assertThat(db.targetRows("SELECT ID FROM PARENT")).isEmpty();
  }

  @Test
  void aChildMovedAwayFromADeletedParentIsUpdatedBeforeACascadingDeleteRuns() {
    // Spec: README.md > Applying changes (a cascading key still defers the parent's deletes)
    // Given
    db.both(
        "CREATE TABLE PARENT (ID INTEGER PRIMARY KEY)",
        "CREATE TABLE CHILD (ID INTEGER PRIMARY KEY,"
            + " PARENT_ID INTEGER REFERENCES PARENT ON DELETE CASCADE)");
    db.source("INSERT INTO PARENT VALUES (2)", "INSERT INTO CHILD VALUES (10, 2)");
    db.target("INSERT INTO PARENT VALUES (1)", "INSERT INTO CHILD VALUES (10, 1)");
    db.tables("tables:\n  - name: PARENT\n    delete: true\n  - name: CHILD\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT PARENT_ID FROM CHILD")).containsExactly("2");
    assertThat(db.targetRows("SELECT ID FROM PARENT")).containsExactly("2");
  }

  @Test
  void aTableThatReferencesItselfDeletesChildRowsBeforeTheirParents() {
    // Spec: README.md > Applying changes (self-referencing tables delete in rounds)
    // Given
    db.both("CREATE TABLE NODE (ID INTEGER PRIMARY KEY, UP INTEGER REFERENCES NODE)");
    db.target(
        "INSERT INTO NODE VALUES (1, NULL)",
        "INSERT INTO NODE VALUES (2, 1)",
        "INSERT INTO NODE VALUES (3, 2)",
        "INSERT INTO NODE VALUES (4, NULL)");
    db.source("INSERT INTO NODE VALUES (4, NULL)");
    db.tables("tables:\n  - name: NODE\n    delete: true\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("3 deleted");
    assertThat(db.targetRows("SELECT ID FROM NODE")).containsExactly("4");
  }

  @Test
  void rowsWithNullKeyValuesAreUpdatedAndDeleted() {
    // Spec: README.md > Applying changes (IS NULL for a null key value)
    // Given
    db.both("CREATE TABLE NOTE (A VARCHAR(5), B VARCHAR(5), BODY VARCHAR(10))");
    db.source("INSERT INTO NOTE VALUES (NULL, 'x', 'new'), ('k', NULL, 'new')");
    db.target(
        "INSERT INTO NOTE VALUES (NULL, 'x', 'old'), ('k', NULL, 'old'), (NULL, NULL, 'gone')");
    db.tables("tables:\n  - name: NOTE\n    key: [A, B]\n    delete: true\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("0 inserted, 2 updated, 1 deleted");
    assertThat(db.targetRows("SELECT BODY FROM NOTE")).containsExactly("new", "new");
  }

  @Test
  void largeObjectsAreComparedAndWritten() {
    // Spec: README.md > Comparing values (LOBs are streamed)
    // Given
    db.both("CREATE TABLE DOC (ID INTEGER PRIMARY KEY, BODY CLOB, BYTES BLOB)");
    db.source("INSERT INTO DOC VALUES (1, REPEAT('a', 20000) || 'z', X'0102'), (2, 'new', NULL)");
    db.target("INSERT INTO DOC VALUES (1, REPEAT('a', 20000) || 'y', X'0102')");
    db.tables("tables:\n  - name: DOC\n");

    // When
    CliRun run = db.sync();
    CliRun again = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("1 inserted, 1 updated");
    assertThat(again.exitCode()).as(again.out()).isZero();
  }

  @Test
  void aRowThatVanishedIsLoggedAndTheRunGoesOnButFailsAtTheEnd() {
    // Spec: README.md > Applying changes (concurrent changes)
    // Given
    db.both("CREATE TABLE LATER (ID INTEGER PRIMARY KEY)");
    db.source(
        "INSERT INTO CUSTOMER VALUES (7001, 'new'), (7002, 'new')", "INSERT INTO LATER VALUES (1)");
    db.target("INSERT INTO CUSTOMER VALUES (7001, 'old'), (7002, 'old')");
    db.tables("tables:\n  - name: CUSTOMER\n  - name: LATER\n");
    db.postHook("INSERT INTO LATER VALUES (2);");
    db.engine.beforeFirstLocatorWrite(() -> db.target("DELETE FROM CUSTOMER WHERE ID = 7001"));

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err())
        .contains("Table 'CUSTOMER': 1 update(s) affected no row")
        .contains("target row(s) 1)")
        .contains("not synchronized")
        .doesNotContain("7001");
    assertThat(run.out()).contains("0 inserted, 1 updated, 0 deleted, 0 unchanged, 1 not applied");
    assertThat(db.targetRows("SELECT NAME FROM CUSTOMER")).containsExactly("new");
    assertThat(db.targetRows("SELECT ID FROM LATER ORDER BY ID")).containsExactly("1", "2");
  }

  @Test
  void aRowWhoseKeyChangedIsNotDeleted() {
    // Spec: README.md > Applying changes (the key check protects a reused locator)
    // Given
    db.both("CREATE TABLE NOTE (CODE VARCHAR(10), BODY VARCHAR(10))");
    db.target("INSERT INTO NOTE VALUES ('mine', 'x')");
    db.tables("tables:\n  - name: NOTE\n    key: [CODE]\n    delete: true\n");
    db.engine.beforeFirstLocatorWrite(() -> db.target("UPDATE NOTE SET CODE = 'theirs'"));

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("1 delete(s) affected no row");
    assertThat(db.targetRows("SELECT CODE FROM NOTE")).containsExactly("theirs");
  }

  @Test
  void aConstraintViolationStopsTheRunWithoutRevealingValues() {
    // Spec: README.md > Errors, repeatability and observability
    // Given
    db.target("ALTER TABLE CUSTOMER ADD CONSTRAINT ONE_NAME UNIQUE (NAME)");
    db.source("INSERT INTO CUSTOMER VALUES (1, 'Zulema'), (2, 'Zulema')");
    db.postHook("INSERT INTO CUSTOMER VALUES (99, 'post');");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err())
        .contains("CUSTOMER", "integrity constraint violation")
        .doesNotContain("Zulema");
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).isEmpty();
  }

  @Test
  void aGeneratedAlwaysIdentityThatDiffersFailsWhenItCannotBeUpdated() {
    // Spec: README.md > Identity columns
    // Given
    db.both("CREATE TABLE ITEM (ID INTEGER PRIMARY KEY, SEQ INTEGER GENERATED ALWAYS AS IDENTITY)");
    db.source("INSERT INTO ITEM (ID) VALUES (1)");
    db.target(
        "INSERT INTO ITEM (ID) VALUES (1)", "DELETE FROM ITEM", "INSERT INTO ITEM (ID) VALUES (1)");
    db.tables("tables:\n  - name: ITEM\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("ITEM", "SEQ", "identity");
  }

  @Test
  void aTableCannotBeSynchronizedWithItself() {
    // Spec: README.md > Validation
    // Given
    Path config = dir.resolve("config").resolve("qa.yml");
    String yaml = read(config);
    String source =
        yaml.substring(
            yaml.indexOf("jdbc:h2:mem:s"), yaml.indexOf('\n', yaml.indexOf("jdbc:h2:mem:s")));
    write(config, yaml.replaceAll("jdbc:h2:mem:t\\w+", source));
    db.source("INSERT INTO CUSTOMER VALUES (1, 'a')");

    // When (the source database has no unprotection marker, so the target is confirmed)
    CliRun run = db.sync("--confirm", "qa");

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("same table");
  }

  private static String read(Path file) {
    try {
      return java.nio.file.Files.readString(file);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  private static void write(Path file, String content) {
    try {
      java.nio.file.Files.writeString(file, content);
    } catch (java.io.IOException e) {
      throw new java.io.UncheckedIOException(e);
    }
  }

  @Test
  void aKeyComputedByTheTargetIsRefusedBeforeAnythingIsWritten() {
    // Spec: README.md > Validation (no key column is computed by the target)
    // Given
    db.source("CREATE TABLE CALC (ID INTEGER PRIMARY KEY, BASE INTEGER)");
    db.target(
        "CREATE TABLE CALC (ID INTEGER GENERATED ALWAYS AS (BASE + 1) PRIMARY KEY,"
            + " BASE INTEGER)");
    db.source("INSERT INTO CALC VALUES (10, 1)");
    db.tables("tables:\n  - name: CALC\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("key column 'ID' is computed by the target");
    assertThat(db.targetRows("SELECT ID FROM CALC")).isEmpty();
  }

  @Test
  void anUnaliasedSetColumnFailsWithoutPrintingTheValueItsLabelHolds() {
    // Spec: README.md > SQL hooks (variable values are never printed)
    // Given
    db.preHook("-- cdb:set SELECT 'Zulema' AS secret\n-- cdb:set SELECT ${secret}\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("cdb:set column 1").contains("alias").doesNotContain("Zulema");
    assertThat(run.out()).doesNotContainIgnoringCase("Zulema");
  }

  @Test
  void anAliasBuiltFromAValueIsNotPrinted() {
    // Spec: README.md > SQL hooks (variable values are never printed)
    // Given
    db.preHook("-- cdb:set SELECT 'Zulema' AS secret\n-- cdb:set SELECT 1 AS \"$${secret}\"\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(run.out()).contains("set 1 variable(s)").doesNotContainIgnoringCase("Zulema");
  }

  @Test
  void aRepeatedAliasBuiltFromAValueIsNotPrinted() {
    // Spec: README.md > SQL hooks (variable values are never printed)
    // Given
    db.preHook(
        "-- cdb:set SELECT 'Zulema' AS secret\n"
            + "-- cdb:set SELECT 1 AS \"$${secret}\", 2 AS \"$${secret}\"\n");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("cdb:set column 2").doesNotContainIgnoringCase("Zulema");
    assertThat(run.out()).doesNotContainIgnoringCase("Zulema");
  }
}
