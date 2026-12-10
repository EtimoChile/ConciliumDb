package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProtectedEnvironmentTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
    db.both("CREATE TABLE CUSTOMER (ID INTEGER PRIMARY KEY)");
    db.source("INSERT INTO CUSTOMER VALUES (1)");
    db.tables("tables:\n  - name: CUSTOMER\n");
    db.preHook("INSERT INTO CUSTOMER VALUES (50);");
    db.environment("protected: true\nlimits:\n  inserts: unlimited\n");
  }

  @AfterEach
  void close() {
    db.close();
  }

  @Test
  void syncRefusesToWriteWithoutConfirmation() {
    // Spec: README.md > Protected environments
    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("protected", "--confirm qa");
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).isEmpty();
  }

  @Test
  void syncRefusesAConfirmationNamingAnotherEnvironment() {
    // Spec: README.md > Protected environments
    // When
    CliRun run = db.sync("--confirm", "QA");

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).isEmpty();
  }

  @Test
  void syncWritesOnceTheEnvironmentIsNamed() {
    // Spec: README.md > Protected environments
    // When
    CliRun run = db.sync("--confirm", "qa");

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER ORDER BY ID")).containsExactly("1", "50");
  }

  @Test
  void diffNeedsNoConfirmation() {
    // Spec: README.md > Protected environments (cdb-diff never needs it)
    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isEqualTo(2);
  }

  @Test
  void aProtectedEnvironmentWithoutLimitsStillLimitsTheChanges() {
    // Spec: README.md > Protected environments (built-in default limits), DEC-030
    // Given: an empty target gets every source row, 100% of inserts, over the default of 50%
    db.environment(true);

    // When
    CliRun run = db.sync("--confirm", "qa");

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("insert(s) exceed the limit of 50%");
    assertThat(db.targetRows("SELECT ID FROM CUSTOMER")).isEmpty();
  }
}
