package cl.etimo.conciliumdb.integration.oracle;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.integration.ApplyFixture;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.oracle.OracleContainer;

/**
 * Contract: README.md > "Applying changes", "Comparing values", "Identity columns" and "SQL hooks"
 * on a disposable Oracle. Opt-in: {@code mvn test -Poracle-integration} (needs Docker).
 */
@Tag("oracle_integration")
class OracleApplyTest {

  private static OracleContainer database;
  private static Connection connection;

  @TempDir static Path dir;

  @BeforeAll
  static void start() throws SQLException {
    database =
        new OracleContainer("gvenzl/oracle-free:23-slim-faststart");
    database.withStartupTimeout(Duration.ofMinutes(5));
    database.start();
    connection =
        DriverManager.getConnection(
            database.getJdbcUrl(), database.getUsername(), database.getPassword());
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

  private static ApplyFixture job() {
    ApplyFixture.Server server =
        new ApplyFixture.Server(
            "oracle", database.getJdbcUrl(), database.getUsername(), database.getPassword());
    return new ApplyFixture(dir, server, server);
  }

  private static void execute(String... statements) throws SQLException {
    try (Statement statement = connection.createStatement()) {
      for (String sql : statements) {
        statement.execute(sql);
      }
    }
  }

  private static List<String> column(String query) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(query)) {
      List<String> values = new ArrayList<>();
      while (rows.next()) {
        values.add(rows.getString(1));
      }
      return values;
    }
  }

  private static String pair(String name, String extra) {
    return "tables:\n  - name: " + name + "_S\n    targetName: " + name + "_T\n" + extra;
  }

  @ParameterizedTest(name = "{1}")
  @CsvSource(
      delimiter = ';',
      quoteCharacter = '"',
      value = {
        "K_INT; NUMBER(10); 1; 2",
        "K_NUM; NUMBER; 0.1; 12345678901234567890.5",
        "K_DEC; NUMBER(10,2); 1.50; 2.25",
        "K_FLOAT; FLOAT; 1.5; 2.5",
        "K_VARCHAR; VARCHAR2(10 CHAR); 'ñandú '; 'z'",
        "K_CHAR; CHAR(5); 'ab'; 'cd'",
        "K_RAW; RAW(8); HEXTORAW('00FF'); HEXTORAW('01')",
        "K_DATE; DATE; TO_DATE('2024-02-29 10:20:30', 'YYYY-MM-DD HH24:MI:SS');"
            + " DATE '2024-03-01'",
        "K_TS; TIMESTAMP(9); TIMESTAMP '2024-01-01 10:20:30.123456789';"
            + " TIMESTAMP '2024-01-02 00:00:00'",
        "K_TSTZ; TIMESTAMP(6) WITH TIME ZONE; TIMESTAMP '2024-01-01 10:20:30.5 -03:00';"
            + " TIMESTAMP '2024-01-02 00:00:00 +00:00'",
        "K_TSLTZ; TIMESTAMP(6) WITH LOCAL TIME ZONE; TIMESTAMP '2024-01-01 10:20:30.5 -03:00';"
            + " TIMESTAMP '2024-01-02 00:00:00 +00:00'"
      })
  void updatesAndDeletesFindTheRowJustReadForEveryKeyType(
      String name, String type, String first, String second) throws SQLException {
    // Spec: README.md > Applying changes (locator and key, IS NULL for a null key value)
    // Given
    execute(
        "CREATE TABLE " + name + "_S (K " + type + ", V VARCHAR2(10))",
        "CREATE TABLE " + name + "_T (K " + type + ", V VARCHAR2(10))",
        "INSERT INTO " + name + "_S VALUES (" + first + ", 'new')",
        "INSERT INTO " + name + "_S VALUES (NULL, 'new')",
        "INSERT INTO " + name + "_T VALUES (" + first + ", 'old')",
        "INSERT INTO " + name + "_T VALUES (" + second + ", 'old')",
        "INSERT INTO " + name + "_T VALUES (NULL, 'old')");
    ApplyFixture job = job().tables(pair(name, "    key: [K]\n    delete: true\n"));

    // When
    ApplyFixture.Run sync = job.sync();
    ApplyFixture.Run diff = job.diff();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(sync.out()).contains("0 inserted, 2 updated, 1 deleted");
    assertThat(diff.exitCode()).as(diff.out() + diff.err()).isZero();
  }

  @Test
  void largeObjectsAreStreamedComparedAndWritten() throws SQLException {
    // Spec: README.md > Comparing values (LOBs)
    // Given
    String columns = " (ID NUMBER PRIMARY KEY, C CLOB, N NCLOB, B BLOB)";
    String big =
        "DECLARE c CLOB; n NCLOB; b BLOB; BEGIN"
            + " c := TO_CLOB(RPAD('a', 4000, 'a')); n := TO_NCLOB(RPAD('ñ', 1000, 'ñ'));"
            + " b := TO_BLOB(HEXTORAW(RPAD('AB', 4000, 'AB')));"
            + " FOR i IN 1..5 LOOP DBMS_LOB.APPEND(c, c); DBMS_LOB.APPEND(n, n);"
            + " DBMS_LOB.APPEND(b, b); END LOOP;"
            + " INSERT INTO LOB_%s VALUES (1, c || '%s', n, b); END;";
    execute(
        "CREATE TABLE LOB_S" + columns,
        "CREATE TABLE LOB_T" + columns,
        big.formatted("S", "z"),
        big.formatted("T", "y"),
        "INSERT INTO LOB_S VALUES (2, EMPTY_CLOB(), NULL, EMPTY_BLOB())",
        "INSERT INTO LOB_S VALUES (3, 'text', N'ñ', HEXTORAW('00'))");
    ApplyFixture job = job().tables(pair("LOB", ""));

    // When
    ApplyFixture.Run sync = job.sync();
    ApplyFixture.Run diff = job.diff();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(sync.out()).contains("2 inserted, 1 updated");
    assertThat(diff.exitCode()).as(diff.out() + diff.err()).isZero();
    assertThat(
            column(
                "SELECT count(*) FROM LOB_S s JOIN LOB_T t ON s.ID = t.ID"
                    + " WHERE s.ID = 1 AND DBMS_LOB.COMPARE(s.C, t.C) = 0"))
        .containsExactly("1");
  }

  @Test
  void aGeneratedAlwaysIdentityTargetFailsUnlessExcluded() throws SQLException {
    // Spec: README.md > Identity columns
    // Given
    execute(
        "CREATE TABLE IDA_S (ID NUMBER PRIMARY KEY, SEQ NUMBER)",
        "CREATE TABLE IDA_T (ID NUMBER PRIMARY KEY, SEQ NUMBER GENERATED ALWAYS AS IDENTITY)",
        "INSERT INTO IDA_S VALUES (1, 40)");

    // When
    ApplyFixture.Run refused = job().tables(pair("IDA", "")).sync();
    ApplyFixture.Run excluded = job().tables(pair("IDA", "    exclude: [SEQ]\n")).sync();

    // Then
    assertThat(refused.exitCode()).isEqualTo(1);
    assertThat(refused.err()).contains("SEQ", "identity");
    assertThat(excluded.exitCode()).as(excluded.err()).isZero();
  }

  @Test
  void aPreHookThatAltersTheTargetDoesNotStopItsReading() throws SQLException {
    // Spec: README.md > SQL hooks (the pre hook runs before the target is read)
    // Given
    execute(
        "CREATE TABLE DDL_S (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE DDL_T (ID NUMBER PRIMARY KEY)",
        "INSERT INTO DDL_S VALUES (1)");
    ApplyFixture job =
        job().tables(pair("DDL", "")).preHook("ALTER TABLE DDL_T ADD (EXTRA NUMBER);");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT ID FROM DDL_T")).containsExactly("1");
  }

  @Test
  void aByDefaultIdentityReceivesTheSourceValue() throws SQLException {
    // Spec: README.md > Identity columns
    // Given
    execute(
        "CREATE TABLE IDD_S (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE IDD_T (ID NUMBER GENERATED BY DEFAULT AS IDENTITY PRIMARY KEY)",
        "INSERT INTO IDD_S VALUES (40)");

    // When
    ApplyFixture.Run sync = job().tables(pair("IDD", "")).sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT ID FROM IDD_T")).containsExactly("40");
  }

  @Test
  void aConstraintViolationNamesTheConstraintAndNoValue() throws SQLException {
    // Spec: README.md > Errors, repeatability and observability
    // Given
    execute(
        "CREATE TABLE UNI_S (ID NUMBER PRIMARY KEY, V VARCHAR2(20))",
        "CREATE TABLE UNI_T (ID NUMBER PRIMARY KEY, V VARCHAR2(20) CONSTRAINT ONE_V UNIQUE)",
        "INSERT INTO UNI_S VALUES (1, 'Zulema')",
        "INSERT INTO UNI_S VALUES (2, 'Zulema')");

    // When
    ApplyFixture.Run sync = job().tables(pair("UNI", "")).sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err()).contains("ONE_V").doesNotContain("Zulema");
  }

  @Test
  void hookVariablesOfEveryKindCanBeBoundAndWrittenAsLiterals() throws SQLException {
    // Spec: README.md > SQL hooks (hook variables)
    // Given
    execute(
        "CREATE TABLE HK_S (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE HK_T (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE HK_LOG (N NUMBER, T VARCHAR2(40), D DATE, TS TIMESTAMP(9),"
            + " TZ TIMESTAMP(9) WITH TIME ZONE, R RAW(8))");
    ApplyFixture job =
        job()
            .tables(pair("HK", ""))
            .preHook(
                "-- cdb:set SELECT 12.5 AS n, q'[o'brien :x]' AS t,"
                    + " TO_DATE('2024-02-29 10:20:30', 'YYYY-MM-DD HH24:MI:SS') AS d,"
                    + " TIMESTAMP '2024-01-01 10:20:30.123456789' AS ts,"
                    + " TIMESTAMP '2024-01-01 10:20:30.5 +02:00' AS tz,"
                    + " HEXTORAW('00FF') AS r FROM dual\n"
                    + "INSERT INTO HK_LOG VALUES (:n, :t, :d, :ts, :tz, :r);\n"
                    + "INSERT INTO HK_LOG (N, T, D, TS) VALUES (${n}, ${t}, ${d}, ${ts});\n");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT count(*) FROM (SELECT DISTINCT N, T, D, TS FROM HK_LOG)"))
        .containsExactly("1");
    assertThat(column("SELECT count(*) FROM HK_LOG WHERE T = 'o''brien :x'")).containsExactly("2");
  }

  @Test
  void hooksMayUseAlternativeQuoting() throws SQLException {
    // Spec: README.md > SQL hooks
    // Given
    execute(
        "CREATE TABLE QQ_S (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE QQ_T (ID NUMBER PRIMARY KEY)",
        "CREATE TABLE QQ_LOG (V VARCHAR2(40))");
    ApplyFixture job =
        job().tables(pair("QQ", "")).preHook("INSERT INTO QQ_LOG VALUES (q'[It's; here]');\n");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT V FROM QQ_LOG")).containsExactly("It's; here");
  }

  @Test
  void anUnaliasedSetColumnDoesNotPrintTheValueItsLabelHolds() throws SQLException {
    // Spec: README.md > SQL hooks (variable values are never printed)
    // Given
    execute(
        "CREATE TABLE LBL_S (ID NUMBER PRIMARY KEY)", "CREATE TABLE LBL_T (ID NUMBER PRIMARY KEY)");
    ApplyFixture job =
        job()
            .tables(pair("LBL", ""))
            .preHook(
                "-- cdb:set SELECT 'Zulema' AS secret FROM dual\n"
                    + "-- cdb:set SELECT ${secret} FROM dual\n");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err()).contains("cdb:set column 1").doesNotContainIgnoringCase("Zulema");
  }
}
