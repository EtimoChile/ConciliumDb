package cl.etimo.conciliumdb.integration.postgresql;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.integration.ApplyFixture;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Contract: README.md > "Applying changes", "Identity columns" and "SQL hooks" on a disposable
 * PostgreSQL. Opt-in: {@code mvn test -Ppostgresql-integration} (needs Docker).
 */
@Tag("postgresql_integration")
class PostgresqlApplyTest {

  private static PostgreSQLContainer database;
  private static Connection connection;

  @TempDir static Path dir;

  @BeforeAll
  static void start() throws SQLException {
    database = new PostgreSQLContainer("postgres:17-alpine");
    database.start();
    ApplyFixture.release(
        new ApplyFixture.Server(
            "postgresql", database.getJdbcUrl(), database.getUsername(), database.getPassword()));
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
            "postgresql", database.getJdbcUrl(), database.getUsername(), database.getPassword());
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
    return "tables:\n  - name: " + name + "_s\n    targetName: " + name + "_t\n" + extra;
  }

  @ParameterizedTest(name = "{1}")
  @CsvSource(
      delimiter = ';',
      quoteCharacter = '"',
      value = {
        "k_int2; smallint; 1; 2",
        "k_int4; integer; 1; 2",
        "k_int8; bigint; 9223372036854775806; 9223372036854775807",
        "k_num; numeric(10,2); 1.50; 2.25",
        "k_anynum; numeric; 0.1000; 12345678901234567890.5",
        "k_text; text; 'a '; 'b'",
        "k_varchar; varchar(10); 'ñandú'; 'z'",
        "k_char; char(5); 'ab'; 'cd'",
        "k_date; date; '2024-02-29'; '2024-03-01'",
        "k_ts; timestamp; '2024-01-01 10:20:30.123456'; '2024-01-02 00:00:00'",
        "k_ts3; timestamp(3); '2024-01-01 10:20:30.123'; '2024-01-02 00:00:00'",
        "k_tstz; timestamptz; '2024-01-01 10:20:30.5-03'; '2024-01-02 00:00:00+00'",
        "k_bytea; bytea; '\\x00ff'; '\\x01'"
      })
  void updatesAndDeletesFindTheRowJustReadForEveryKeyType(
      String name, String type, String first, String second) throws SQLException {
    // Spec: README.md > Applying changes (locator and key, IS NULL for a null key value)
    // Given
    execute(
        "CREATE TABLE " + name + "_s (k " + type + ", v text)",
        "CREATE TABLE " + name + "_t (k " + type + ", v text)",
        "INSERT INTO " + name + "_s VALUES (" + first + ", 'new'), (NULL, 'new')",
        "INSERT INTO "
            + name
            + "_t VALUES ("
            + first
            + ", 'old'), ("
            + second
            + ", 'old'), (NULL, 'old')");
    ApplyFixture job = job().tables(pair(name, "    key: [k]\n    delete: true\n"));

    // When
    ApplyFixture.Run sync = job.sync();
    ApplyFixture.Run diff = job.diff();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(sync.out()).contains("0 inserted, 2 updated, 1 deleted");
    assertThat(diff.exitCode()).as(diff.out() + diff.err()).isZero();
  }

  @Test
  void aGeneratedAlwaysIdentityReceivesTheSourceValue() throws SQLException {
    // Spec: README.md > Identity columns
    // Given
    execute(
        "CREATE TABLE ident_s (id integer PRIMARY KEY, v text)",
        "CREATE TABLE ident_t (id integer GENERATED ALWAYS AS IDENTITY PRIMARY KEY, v text)",
        "INSERT INTO ident_s VALUES (40, 'a')");
    ApplyFixture job = job().tables(pair("ident", ""));

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT id FROM ident_t")).containsExactly("40");
  }

  @Test
  void aConstraintViolationNamesTheConstraintAndNoValue() throws SQLException {
    // Spec: README.md > Errors, repeatability and observability
    // Given
    execute(
        "CREATE TABLE uni_s (id integer PRIMARY KEY, v text)",
        "CREATE TABLE uni_t (id integer PRIMARY KEY, v text CONSTRAINT one_v UNIQUE)",
        "INSERT INTO uni_s VALUES (1, 'Zulema'), (2, 'Zulema')");
    ApplyFixture job = job().tables(pair("uni", ""));

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err()).contains("one_v").doesNotContain("Zulema");
  }

  @Test
  void hookVariablesOfEveryKindCanBeBoundAndWrittenAsLiterals() throws SQLException {
    // Spec: README.md > SQL hooks (hook variables)
    // Given
    execute(
        "CREATE TABLE hk_s (id integer PRIMARY KEY)",
        "CREATE TABLE hk_t (id integer PRIMARY KEY)",
        "CREATE TABLE hk_log (n numeric, t text, d date, ts timestamp, tz timestamptz,"
            + " b boolean, x bytea)");
    ApplyFixture job =
        job()
            .tables(pair("hk", ""))
            .preHook(
                "-- cdb:set SELECT 12.5 AS n, 'o''brien \\ $$' AS t, DATE '2024-02-29' AS d,"
                    + " TIMESTAMP '2024-01-01 10:20:30.5' AS ts,"
                    + " TIMESTAMPTZ '2024-01-01 10:20:30+02' AS tz, true AS b,"
                    + " '\\x00ff'::bytea AS x\n"
                    + "INSERT INTO hk_log VALUES (:n, :t, :d, :ts, :tz, :b, :x);\n"
                    + "INSERT INTO hk_log (n, t, d, ts, b) VALUES (${n}, ${t}, ${d}, ${ts}, ${b});\n");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT count(*) FROM (SELECT DISTINCT n, t, d, ts, b FROM hk_log) r"))
        .containsExactly("1");
    assertThat(column("SELECT count(*) FROM hk_log WHERE t = 'o''brien \\ $$'"))
        .containsExactly("2");
  }

  @Test
  void aRejectedValueThatReadsLikeANameIsNotPrinted() throws SQLException {
    // Spec: README.md > Errors, repeatability and observability
    // Given
    execute(
        "CREATE TABLE leak_s (id integer PRIMARY KEY)",
        "CREATE TABLE leak_t (id integer PRIMARY KEY)",
        "CREATE TABLE leak_v (v text)",
        "INSERT INTO leak_v VALUES ('constraint \"private-row-value\"')");
    ApplyFixture job =
        job().tables(pair("leak", "")).preHook("SELECT CAST(v AS integer) FROM leak_v;");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err())
        .contains("pre hook statement 1 failed")
        .doesNotContain("private-row-value");
  }

  @ParameterizedTest
  @CsvSource({"regproc, privatevalue", "regclass, privatevalue", "regtype, int4 privatevalue"})
  void aValueQuotedByAnErrorOfTheStatementClassIsNotPrinted(String type, String value)
      throws SQLException {
    // Spec: README.md > Errors, repeatability and observability
    // Given: casting a stored text to a catalog type fails with an SQLState of class 42
    String name = "cat_" + type;
    execute(
        "CREATE TABLE " + name + "_s (id integer PRIMARY KEY)",
        "CREATE TABLE " + name + "_t (id integer PRIMARY KEY)",
        "CREATE TABLE " + name + "_v (v text)",
        "INSERT INTO " + name + "_v VALUES ('" + value + "')");
    ApplyFixture job =
        job().tables(pair(name, "")).preHook("SELECT CAST(v AS " + type + ") FROM " + name + "_v;");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err())
        .contains("pre hook statement 1 failed", "SQLState 42")
        .doesNotContain("private");
  }

  @Test
  void aFilterMayUseTheQuestionMarkOperators() throws SQLException {
    // Spec: README.md > Tables file (where is sent as written)
    // Given
    execute(
        "CREATE TABLE op_s (id integer PRIMARY KEY, p jsonb)",
        "CREATE TABLE op_t (id integer PRIMARY KEY, p jsonb)",
        "INSERT INTO op_s VALUES (1, '{\"on\": 1}'), (2, '{\"off\": 1}')");
    ApplyFixture job = job().tables(pair("op", "    where: p ? 'on'\n"));

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT id FROM op_t")).containsExactly("1");
  }

  @Test
  void hooksMayUseEscapeStringsNestedCommentsAndDollarQuotes() throws SQLException {
    // Spec: README.md > SQL hooks
    // Given
    execute(
        "CREATE TABLE q_s (id integer PRIMARY KEY)",
        "CREATE TABLE q_t (id integer PRIMARY KEY)",
        "CREATE TABLE q_log (v text)");
    ApplyFixture job =
        job()
            .tables(pair("q", ""))
            .preHook(
                "/* outer /* inner; */ still; comment */\n"
                    + "INSERT INTO q_log VALUES (E'O\\'Brien; x');\n"
                    + "INSERT INTO q_log VALUES ($$it's$$);\n");

    // When
    ApplyFixture.Run sync = job.sync();

    // Then
    assertThat(sync.exitCode()).as(sync.err()).isZero();
    assertThat(column("SELECT v FROM q_log ORDER BY v COLLATE \"C\""))
        .containsExactly("O'Brien; x", "it's");
  }

  @Test
  void aComputedTargetKeyIsRefused() throws SQLException {
    // Spec: README.md > Validation
    // Given
    execute(
        "CREATE TABLE calc_s (id integer PRIMARY KEY, base integer)",
        "CREATE TABLE calc_t (id integer GENERATED ALWAYS AS (base + 1) STORED PRIMARY KEY,"
            + " base integer)",
        "INSERT INTO calc_s VALUES (10, 1)");

    // When
    ApplyFixture.Run sync = job().tables(pair("calc", "")).sync();

    // Then
    assertThat(sync.exitCode()).isEqualTo(1);
    assertThat(sync.err()).contains("is computed by the target");
    assertThat(column("SELECT count(*) FROM calc_t")).containsExactly("0");
  }
}
