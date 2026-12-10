package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class DeclaredConversionTest {

  @TempDir Path dir;
  private Workbench db;

  @BeforeEach
  void open() {
    db = new Workbench(dir);
  }

  @AfterEach
  void close() {
    db.close();
  }

  private void table(String sourceType, String targetType) {
    db.source("CREATE TABLE T (ID INTEGER PRIMARY KEY, V " + sourceType + ")");
    db.target("CREATE TABLE T (ID INTEGER PRIMARY KEY, V " + targetType + ")");
  }

  private void declare(String conversion) {
    db.tables("tables:\n  - name: T\n    conversions:\n      V: " + conversion + "\n");
  }

  private static final String YES_NO = "{boolean: {true: 'Y', false: 'N'}}";

  @Test
  void declaredTextsAreWrittenAsBooleansAndASecondRunWritesNothing() {
    // Spec: README.md > Declared conversions
    // Given
    table("VARCHAR(5)", "BOOLEAN");
    declare(YES_NO);
    db.source("INSERT INTO T VALUES (1, 'Y'), (2, 'N'), (3, NULL)");
    db.target("INSERT INTO T VALUES (1, FALSE)");

    // When
    CliRun run = db.sync();
    CliRun again = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT ID, V FROM T ORDER BY ID"))
        .containsExactly("1|TRUE", "2|FALSE", "3|null");
    assertThat(again.exitCode()).as(again.err()).isZero();
  }

  @Test
  void booleansAreWrittenAsTheDeclaredTexts() {
    // Spec: README.md > Declared conversions
    // Given
    table("BOOLEAN", "VARCHAR(5)");
    declare(YES_NO);
    db.source("INSERT INTO T VALUES (1, TRUE), (2, FALSE)");
    db.target("INSERT INTO T VALUES (2, 'n')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT ID, V FROM T ORDER BY ID")).containsExactly("1|Y", "2|N");
  }

  @ParameterizedTest
  @ValueSource(strings = {"y", "S", "", "Y "})
  void aTextOutsideTheMapFailsWithoutPrintingIt(String text) {
    // Spec: README.md > Declared conversions
    // Given
    table("VARCHAR(5)", "BOOLEAN");
    declare("{boolean: {true: 'Y', false: 'N'}}");
    db.source("INSERT INTO T VALUES (1, '" + text + "')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("'T'", "'V'", "neither of the two");
    assertThat(db.targetRows("SELECT ID FROM T")).isEmpty();
  }

  @Test
  void localTimesAreReadInTheDeclaredTimeZone() {
    // Spec: README.md > Declared conversions
    // Given
    table("TIMESTAMP", "TIMESTAMP WITH TIME ZONE");
    declare("{timeZone: America/Santiago}");
    db.source("INSERT INTO T VALUES (1, TIMESTAMP '2026-01-15 12:00:00')");

    // When
    CliRun run = db.sync();
    CliRun again = db.diff();

    // Then: Santiago is three hours behind UTC in January
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(
            db.targetRows(
                "SELECT ID FROM T WHERE V = TIMESTAMP WITH TIME ZONE '2026-01-15 15:00:00+00'"))
        .containsExactly("1");
    assertThat(again.exitCode()).as(again.err()).isZero();
  }

  @Test
  void instantsAreWrittenAsLocalTimesOfTheDeclaredTimeZone() {
    // Spec: README.md > Declared conversions
    // Given
    table("TIMESTAMP WITH TIME ZONE", "TIMESTAMP");
    declare("{timeZone: '+02:00'}");
    db.source("INSERT INTO T VALUES (1, TIMESTAMP WITH TIME ZONE '2026-01-15 23:30:00+00')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT V FROM T")).containsExactly("2026-01-16 01:30:00");
  }

  @ParameterizedTest
  @CsvSource({
    "TIMESTAMP, TIMESTAMP WITH TIME ZONE, TIMESTAMP '2026-03-29 02:30:00', does not exist",
    "TIMESTAMP, TIMESTAMP WITH TIME ZONE, TIMESTAMP '2026-10-25 02:30:00', happens twice",
    "TIMESTAMP WITH TIME ZONE, TIMESTAMP,"
        + " TIMESTAMP WITH TIME ZONE '2026-10-25 00:30:00+00', happens twice"
  })
  void aTimeThatTheClocksSkipOrRepeatFails(
      String sourceType, String targetType, String literal, String reason) {
    // Spec: README.md > Declared conversions (no value is guessed)
    // Given
    table(sourceType, targetType);
    declare("{timeZone: Europe/Madrid}");
    db.source("INSERT INTO T VALUES (1, " + literal + ")");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("'V'", reason).doesNotContain("02:30", "00:30");
  }

  @ParameterizedTest
  @CsvSource({"hex, 00FF10", "base64, AP8Q"})
  void binaryIsWrittenAsTextInTheDeclaredEncodingAndReadBack(String encoding, String text) {
    // Spec: README.md > Declared conversions
    // Given
    table("VARBINARY(20)", "VARCHAR(20)");
    declare("{encoding: " + encoding + "}");
    db.source("INSERT INTO T VALUES (1, X'00ff10')");

    // When
    CliRun run = db.sync();
    CliRun again = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT V FROM T")).containsExactly(text);
    assertThat(again.exitCode()).as(again.err()).isZero();
  }

  @Test
  void aTargetHexTextInLowerCaseAlreadyHoldsTheBytes() {
    // Spec: README.md > Declared conversions
    // Given
    table("VARBINARY(20)", "VARCHAR(20)");
    declare("{encoding: hex}");
    db.source("INSERT INTO T VALUES (1, X'ab')");
    db.target("INSERT INTO T VALUES (1, 'ab')");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
  }

  @Test
  void textIsWrittenAsItsUtf8Bytes() {
    // Spec: README.md > Declared conversions
    // Given
    table("VARCHAR(20)", "VARBINARY(20)");
    declare("{encoding: utf-8}");
    db.source("INSERT INTO T VALUES (1, 'ñ')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).as(run.err()).isZero();
    assertThat(db.targetRows("SELECT RAWTOHEX(V) FROM T")).containsExactly("c3b1");
  }

  @ParameterizedTest
  @CsvSource({
    "VARCHAR(20), VARBINARY(20), 'ABC', hex, not hexadecimal",
    "VARCHAR(20), VARBINARY(20), 'AP8', base64, not base64",
    "VARCHAR(20), VARBINARY(20), 'AB==', base64, not base64",
    "VARBINARY(20), VARCHAR(20), X'c328', utf-8, not valid UTF-8",
    "VARBINARY(20), CHAR(5), X'4120', utf-8, end in a blank",
    "VARBINARY(20), CHAR(5), X'20', utf-8, end in a blank"
  })
  void aValueThatTheEncodingCannotKeepFails(
      String sourceType, String targetType, String literal, String encoding, String reason) {
    // Spec: README.md > Declared conversions
    // Given
    table(sourceType, targetType);
    declare("{encoding: " + encoding + "}");
    String value = literal.startsWith("X") ? literal : "'" + literal.replace("'", "") + "'";
    db.source("INSERT INTO T VALUES (1, " + value + ")");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("'V'", reason);
    assertThat(db.targetRows("SELECT ID FROM T")).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = ';',
      value = {
        "{boolean: {true: yes, false: no}}; must be quoted",
        "{boolean: {true: 'Y', false: 'Y'}}; must differ",
        "{boolean: {true: 'Y', false: ''}}; not empty",
        "{boolean: {true: 'Y'}}; 'true' and 'false'",
        "{timeZone: Mars/Olympus}; must be a region",
        "{encoding: rot13}; hex, base64 or utf-8",
        "{timezone: UTC}; Unknown field 'timezone'",
        "{timeZone: UTC, encoding: hex}; must declare one of",
        "hex; must declare one of",
        "{timeZone: UTC}; between a timestamp with time zone and one without",
        "{encoding: hex}; between binary and text"
      })
  void aWrongDeclarationFailsBeforeAnyRowIsRead(String conversion, String reason) {
    // Spec: README.md > Declared conversions, Validation
    // Given
    table("VARCHAR(5)", "BOOLEAN");
    declare(conversion);
    db.source("INSERT INTO T VALUES (1, 'Y')");

    // When
    CliRun run = db.sync();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains(reason);
    assertThat(db.targetRows("SELECT ID FROM T")).isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"ID, key columns are never converted", "NOPE, does not have"})
  void aDeclarationOnAKeyOrUnknownColumnFails(String column, String reason) {
    // Spec: README.md > Declared conversions
    // Given
    table("VARCHAR(5)", "BOOLEAN");
    db.tables(
        "tables:\n  - name: T\n    conversions:\n      V: "
            + YES_NO
            + "\n      "
            + column
            + ": "
            + YES_NO
            + "\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains(reason);
  }

  @Test
  void withoutADeclarationTheTableFailsSayingWhatToDeclare() {
    // Spec: README.md > Type conversions
    // Given
    table("VARCHAR(5)", "BOOLEAN");
    db.tables("tables:\n  - name: T\n");

    // When
    CliRun run = db.diff();

    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("'boolean' in 'conversions'");
  }
}
