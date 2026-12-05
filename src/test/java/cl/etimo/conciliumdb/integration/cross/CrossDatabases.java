package cl.etimo.conciliumdb.integration.cross;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.core.Values;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.testcontainers.oracle.OracleContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/**
 * Test helper for the cross-engine tests: one Oracle and one PostgreSQL container for the whole
 * test run, shared by the test classes and removed when the JVM ends, and columns of a declared
 * type written and read through the engine contract, as a synchronization writes and reads them.
 */
final class CrossDatabases {

  /** One database: its engine, an open connection and the SQL type of a table's row number. */
  record Database(String name, DatabaseEngine engine, Connection connection, String idType) {}

  /** A column {@code V} of its own table, as the engine describes it. */
  record Column(Database database, String table, String declared, ColumnType type) {

    @Override
    public String toString() {
      return database.name() + " " + declared;
    }
  }

  /** A transfer of values from a source column to a target column, as each column holds them. */
  record Transfer(List<Object> source, List<Object> expected, List<Object> target) {}

  private static final AtomicInteger TABLES = new AtomicInteger();

  private static Database oracle;
  private static Database postgresql;

  private CrossDatabases() {}

  static synchronized Database oracle() throws SQLException {
    if (oracle == null) {
      // the database takes about two minutes to open on a modest machine
      OracleContainer container =
          new OracleContainer("gvenzl/oracle-free:23-slim-faststart")
              .withStartupTimeout(Duration.ofMinutes(5));
      container.start();
      oracle =
          new Database(
              "Oracle",
              new OracleEngine(),
              DriverManager.getConnection(
                  container.getJdbcUrl(), container.getUsername(), container.getPassword()),
              "NUMBER(10)");
    }
    return oracle;
  }

  static synchronized Database postgresql() throws SQLException {
    if (postgresql == null) {
      PostgreSQLContainer container = new PostgreSQLContainer("postgres:17-alpine");
      container.start();
      postgresql =
          new Database(
              "PostgreSQL",
              new PostgresqlEngine(),
              DriverManager.getConnection(
                  container.getJdbcUrl(), container.getUsername(), container.getPassword()),
              "integer");
    }
    return postgresql;
  }

  /** Creates a table with a row number and a column {@code V} of type {@code declared}. */
  static Column column(Database database, String declared) throws SQLException {
    String table = "CV_" + TABLES.incrementAndGet();
    try (Statement statement = database.connection().createStatement()) {
      statement.execute(
          "CREATE TABLE "
              + ReadQuery.quote(table)
              + " (\"ID\" "
              + database.idType()
              + " NOT NULL, \"V\" "
              + declared
              + ")");
    }
    ColumnType type =
        database
            .engine()
            .describe(database.connection(), null, table)
            .orElseThrow()
            .column("V")
            .orElseThrow()
            .type();
    return new Column(database, table, declared, type);
  }

  /** Replaces the rows of the column's table with {@code values}, bound by the engine. */
  static void write(Column column, List<Object> values) throws SQLException {
    Connection connection = column.database().connection();
    DatabaseEngine engine = column.database().engine();
    try (Statement statement = connection.createStatement()) {
      statement.execute("DELETE FROM " + ReadQuery.quote(column.table()));
    }
    try (PreparedStatement insert =
        connection.prepareStatement(
            "INSERT INTO "
                + ReadQuery.quote(column.table())
                + " (\"ID\", \"V\") VALUES (?, "
                + engine.placeholder(column.type())
                + ")")) {
      for (int i = 0; i < values.size(); i++) {
        insert.setInt(1, i);
        engine.bind(insert, 2, values.get(i), column.type());
        insert.executeUpdate();
      }
    }
  }

  /** The column's values in row order, read by the engine. */
  static List<Object> read(Column column) throws SQLException {
    DatabaseEngine engine = column.database().engine();
    List<Object> values = new ArrayList<>();
    try (Statement statement = column.database().connection().createStatement();
        ResultSet rows =
            statement.executeQuery(
                "SELECT "
                    + engine.selectExpression(column.type(), "\"V\"")
                    + " FROM "
                    + ReadQuery.quote(column.table())
                    + " ORDER BY \"ID\"")) {
      while (rows.next()) {
        values.add(engine.read(rows, 1, column.type()));
      }
    }
    return values;
  }

  /** Writes {@code values} into the column and reads them back as the column holds them. */
  static List<Object> stored(Column column, Object... values) throws SQLException {
    write(column, Arrays.asList(values));
    return read(column);
  }

  /**
   * Writes {@code values} into {@code source}, reads them back, converts each to {@code target}
   * ({@link Values#toTarget}), writes the results into {@code target} and reads them back.
   */
  static Transfer transfer(Column source, Column target, List<Object> values) throws SQLException {
    write(source, values);
    List<Object> read = read(source);
    List<Object> expected = new ArrayList<>();
    for (Object value : read) {
      expected.add(Values.toTarget(value, source.type(), target.type()));
    }
    write(target, expected);
    return new Transfer(read, expected, read(target));
  }

  /**
   * Checks that every value of {@code values} goes from {@code source} into {@code target} and
   * comes back from the target column as converted, so that the merge finds nothing to update.
   */
  static Transfer assertCarried(Column source, Column target, Object... values)
      throws SQLException {
    Transfer transfer = transfer(source, target, Arrays.asList(values));
    for (int i = 0; i < values.length; i++) {
      String what = source + " -> " + target + ", row " + i;
      Object stored = Values.stored(transfer.target().get(i), target.type());
      assertThat(Values.equal(transfer.expected().get(i), stored))
          .as("%s: %s written, %s read", what, transfer.expected().get(i), stored)
          .isTrue();
      assertThat(
              Values.matches(
                  transfer.source().get(i), source.type(), transfer.target().get(i), target.type()))
          .as("%s: the target holds the source value", what)
          .isTrue();
    }
    return transfer;
  }

  /**
   * Checks that each of {@code values}, once stored in {@code source}, fails the conversion into
   * {@code target} instead of being altered.
   */
  static void assertRefused(Column source, Column target, Object... values) throws SQLException {
    for (Object value : stored(source, values)) {
      assertThatThrownBy(() -> Values.toTarget(value, source.type(), target.type()))
          .as("%s -> %s", source, target)
          .isInstanceOf(ValueException.class);
    }
  }

  /**
   * Checks that {@code target} itself would alter {@code value} without an error, so that the
   * refusal of {@link #assertRefused} is what keeps it intact.
   */
  static void assertAlteredByTheDatabase(Column target, Object value) throws SQLException {
    Object read = stored(target, value).getFirst();
    assertThat(Values.equal(value, read)).as("%s stores %s as %s", target, value, read).isFalse();
  }
}
