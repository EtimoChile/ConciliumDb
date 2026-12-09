package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutomaticProtectionTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY)");
    for (int id = 1; id <= 10; id++) {
      db.both("INSERT INTO CUSTOMER VALUES (" + id + ")");
    }
    db.source("INSERT INTO CUSTOMER VALUES (11)");
    db.tables("tables:\n  - name: CUSTOMER\n");
    db.preHook("INSERT INTO CUSTOMER VALUES (50);");
  }

  @AfterEach
  void close() {
    db.close();
  }

  @Test
  void aDatabaseWithoutTheMarkerIsProtected() {
    // Spec: README.md > Protected environments (automatic protection), DEC-031
    // Given
    db.unmarked();

    // When
    CliRun run = db.sync();

    // Then: refused before the pre hook or any write
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("protected", "CDB_UNPROTECTED", "--confirm qa");
    assertThat(db.targetRows("SELECT COUNT(*) FROM CUSTOMER")).containsExactly("10");
  }

  @Test
  void aDatabaseWithoutTheMarkerIsWrittenOnceTheEnvironmentIsNamed() {
    // Spec: README.md > Protected environments (automatic protection), DEC-031
    // Given
    db.unmarked();

    // When
    CliRun run = db.sync("--confirm", "qa");

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT COUNT(*) FROM CUSTOMER")).containsExactly("12");
  }

  @Test
  void aMarkerNamingAnotherEnvironmentDoesNotRelease() {
    // Spec: README.md > Protected environments: a clone of another environment stays protected
    // Given
    db.marker("prod");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("--confirm qa");
  }

  @Test
  void aMarkerWithMoreThanOneRowDoesNotRelease() {
    // Spec: README.md > Protected environments: an ambiguous marker protects
    // Given
    db.target("INSERT INTO CDB_UNPROTECTED VALUES ('qa')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
  }

  @Test
  void aReleasedDatabaseFollowsTheConfiguration() {
    // Spec: README.md > Protected environments: with the marker, the configuration decides
    // Given: not protected by configuration, and an empty target (100% inserts) is not limited
    db.target("DELETE FROM CUSTOMER");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT COUNT(*) FROM CUSTOMER")).containsExactly("12");
  }

  @Test
  void theMarkerNeverRemovesTheProtectionOfTheConfiguration() {
    // Spec: README.md > Protected environments: the marker only releases the automatic one
    // Given
    db.environment(true);

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("--confirm qa");
  }

  @Test
  void aDatabaseWithoutTheMarkerGetsTheDefaultLimits() {
    // Spec: README.md > Protected environments (default limits apply to protected databases)
    // Given: an empty target is 100% inserts, over the default of 50%
    db.unmarked();
    db.target("DELETE FROM CUSTOMER");

    // When
    CliRun run = db.sync("--confirm", "qa");

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("insert(s) exceed the limit of 50%");
    assertThat(db.targetRows("SELECT COUNT(*) FROM CUSTOMER")).containsExactly("0");
  }

  @Test
  void diffNeedsNoMarker() {
    // Spec: README.md > Protected environments (cdb-diff writes nothing)
    // Given
    db.unmarked();

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
  }
}
