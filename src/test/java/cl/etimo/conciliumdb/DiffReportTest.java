package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiffReportTest {

  private static final String HEADER = "source,target,table,difference,key,columns\r\n";

  @TempDir Path dir;
  private Workbench db;
  private Path report;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY, NAME VARCHAR(50), CITY VARCHAR(50))");
    db.tables("tables:\n  - name: CUSTOMER\n    delete: true\n");
    report = dir.resolve("differences.csv");
  }

  @AfterEach
  void close() {
    db.close();
  }

  @Test
  void eachDifferenceIsListedWithItsKeyAndColumnNamesButNoOtherValue() throws IOException {
    // Spec: README.md > Difference report
    // Given
    db.source("INSERT INTO CUSTOMER VALUES (1, 'Alicia', 'Arica'), (2, 'Bruno', 'Buin')");
    db.source("INSERT INTO CUSTOMER VALUES (3, 'Carla', 'Calama')");
    db.target("INSERT INTO CUSTOMER VALUES (2, 'Bruno', 'Buin'), (3, 'Old', 'Calama')");
    db.target("INSERT INTO CUSTOMER VALUES (4, 'Dario', 'Dalcahue')");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
    assertThat(Files.readString(report))
        .isEqualTo(
            HEADER
                + "SRC,TGT,CUSTOMER,insert,\"{\"\"ID\"\":\"\"1\"\"}\",[]\r\n"
                + "SRC,TGT,CUSTOMER,update,\"{\"\"ID\"\":\"\"3\"\"}\",\"[\"\"NAME\"\"]\"\r\n"
                + "SRC,TGT,CUSTOMER,delete,\"{\"\"ID\"\":\"\"4\"\"}\",[]\r\n");
    assertThat(run.out() + run.err()).doesNotContain("Alicia", "Carla", "Dario", "\"ID\"");
  }

  @Test
  void aCompositeKeyKeepsItsSeparatorsAndNullsUnambiguous() throws IOException {
    // Spec: README.md > Difference report
    // Given
    db.both("CREATE TABLE NOTE (CODE VARCHAR(30), PART VARCHAR(30), BODY VARCHAR(30))");
    db.source("INSERT INTO NOTE VALUES ('a,\"b\"\\' || CHAR(10), NULL, 'text')");
    db.tables("tables:\n  - name: NOTE\n    key: [CODE, PART]\n");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
    assertThat(Files.readString(report))
        .isEqualTo(
            HEADER
                + "SRC,TGT,NOTE,insert,"
                + "\"{\"\"CODE\"\":\"\"a,\\\"\"b\\\"\"\\\\\\n\"\",\"\"PART\"\":null}\",[]\r\n");
  }

  @Test
  void tablesInSyncGiveAReportWithItsHeaderOnly() throws IOException {
    // Spec: README.md > Difference report
    // Given
    db.both("INSERT INTO CUSTOMER VALUES (1, 'Alicia', 'Arica')");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(Files.readString(report)).isEqualTo(HEADER);
  }

  @Test
  void anExistingFileIsNeitherOverwrittenNorRemoved() throws IOException {
    // Spec: README.md > Difference report
    // Given
    Files.writeString(report, "keep me");
    db.source("INSERT INTO CUSTOMER VALUES (1, 'Alicia', 'Arica')");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("differences.csv", "already exists");
    assertThat(run.out()).doesNotContain("source,");
    assertThat(Files.readString(report)).isEqualTo("keep me");
  }

  @Test
  void aRunThatFailsLeavesNoPartialReport() {
    // Spec: README.md > Difference report
    // Given: the first table has a difference and the second does not exist on the target
    db.source("INSERT INTO CUSTOMER VALUES (1, 'Alicia', 'Arica')");
    db.source("CREATE TABLE MISSING (ID INTEGER PRIMARY KEY)");
    db.job("version: 1\ntransfers:\n  - source: SRC\n    target: TGT\n");
    db.tables("tables:\n  - name: CUSTOMER\n  - name: MISSING\n");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(report).doesNotExist();
  }

  @Test
  void aFailureWhileMergingRemovesTheLinesAlreadyWritten() {
    // Spec: README.md > Difference report, Comparing values
    // Given: the second row holds a text that is not a number, into a number
    db.source("CREATE TABLE ITEM (ID INTEGER PRIMARY KEY, NAME VARCHAR(50))");
    db.target("CREATE TABLE ITEM (ID INTEGER PRIMARY KEY, NAME INTEGER)");
    db.source("INSERT INTO ITEM VALUES (1, '7'), (2, 'Alicia')");
    db.tables("tables:\n  - name: ITEM\n");

    // When
    CliRun run = db.diff("--report", report.toString());

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("ITEM", "NAME").doesNotContain("Alicia");
    assertThat(report).doesNotExist();
  }

  @Test
  void cdbSyncDoesNotWriteReports() {
    // Spec: README.md > Commands
    // When
    CliRun run = db.sync("--report", report.toString());

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("Unknown argument: --report");
    assertThat(report).doesNotExist();
  }
}
