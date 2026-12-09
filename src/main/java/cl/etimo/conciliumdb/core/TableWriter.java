package cl.etimo.conciliumdb.core;

import static cl.etimo.conciliumdb.db.ReadQuery.quote;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.TableDescription;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Writes the changes of one table to the target (README.md > "Applying changes", DEC-008): JDBC
 * batches of {@value #BATCH} rows, each committed; deletes kept as locator and key until {@link
 * #delete}. An update or delete that affects no row is reported at once and counted, and the run
 * goes on (DEC-021).
 */
final class TableWriter implements AutoCloseable {

  static final int BATCH = 500;

  /** A delete kept for the end of the step. */
  private record Delete(long row, String locator, List<Object> key) {}

  /** An open batch and the target row number of each of its entries. */
  private static final class Batch {
    private final PreparedStatement statement;
    private final List<Long> rows = new ArrayList<>();

    Batch(PreparedStatement statement) {
      this.statement = statement;
    }
  }

  private final Connection connection;
  private final DatabaseEngine engine;
  private final TablePlan plan;
  private final Consumer<String> log;
  private final String table;
  private final List<TablePlan.Column> insertColumns;
  private final List<TablePlan.Column> updateColumns;
  private final Map<List<Boolean>, Batch> updates = new LinkedHashMap<>();
  private final List<Delete> deletes = new ArrayList<>();
  private Batch inserts;
  private int uncommitted;
  private long inserted;
  private long updated;
  private long deleted;
  private long missed;

  TableWriter(Connection connection, DatabaseEngine engine, TablePlan plan, Consumer<String> log) {
    this.connection = connection;
    this.engine = engine;
    this.plan = plan;
    this.log = log;
    this.table = quote(plan.targetSchema()) + "." + quote(plan.targetTable());
    this.insertColumns = plan.columns().stream().filter(TablePlan.Column::inserted).toList();
    this.updateColumns = plan.columns().stream().filter(TablePlan.Column::updated).toList();
  }

  long inserted() {
    return inserted;
  }

  long updated() {
    return updated;
  }

  long deleted() {
    return deleted;
  }

  /** Updates and deletes that affected no row. */
  long missed() {
    return missed;
  }

  boolean hasDeletes() {
    return !deletes.isEmpty();
  }

  /**
   * Inserts a row.
   *
   * @param values the values as the target stores them, one per column of the plan
   */
  void insert(List<Object> values) {
    try {
      if (inserts == null) {
        inserts = new Batch(connection.prepareStatement(insertSql()));
      }
      boolean lob = holdsLob(values, insertColumns);
      if (lob) {
        // a streamed value is written on its own, after what the batch already holds
        flushInserts();
      }
      int index = 1;
      for (int i = 0; i < plan.columns().size(); i++) {
        TablePlan.Column column = plan.columns().get(i);
        if (column.inserted()) {
          engine.bind(inserts.statement, index++, values.get(i), column.target().type());
        }
      }
      if (lob) {
        inserted += inserts.statement.executeUpdate();
        committed(1);
        return;
      }
      inserts.statement.addBatch();
      inserts.rows.add(0L);
      if (inserts.rows.size() == BATCH) {
        flushInserts();
      }
    } catch (SQLException e) {
      throw failed("insert", e);
    }
  }

  /**
   * Updates the row {@code target} was read from.
   *
   * @param values the new values as the target stores them, one per column of the plan
   */
  void update(List<Object> values, Merge.Row target) {
    try {
      List<Object> key = keyValues(target);
      List<Boolean> nulls = key.stream().map(v -> v == null).toList();
      Batch batch = updates.get(nulls);
      if (batch == null) {
        batch = new Batch(connection.prepareStatement(updateSql(nulls)));
        updates.put(nulls, batch);
      }
      boolean lob = holdsLob(values, updateColumns);
      int index = 1;
      if (lob) {
        flushInserts();
        flushUpdates(batch);
      }
      for (int i = 0; i < plan.columns().size(); i++) {
        TablePlan.Column column = plan.columns().get(i);
        if (column.updated()) {
          engine.bind(batch.statement, index++, values.get(i), column.target().type());
        }
      }
      bindRow(batch.statement, index, target.locator(), key);
      if (lob) {
        int count = batch.statement.executeUpdate();
        updated += count;
        if (count == 0) {
          missed("update", List.of(target.number()));
        }
        committed(1);
        return;
      }
      batch.statement.addBatch();
      batch.rows.add(target.number());
      if (batch.rows.size() == BATCH) {
        // rows an update may refer to are inserted first
        flushInserts();
        flushUpdates(batch);
      }
    } catch (SQLException e) {
      throw failed("update", e);
    }
  }

  /** Keeps the delete of {@code target} for {@link #delete}. */
  void keepDelete(Merge.Row target) {
    deletes.add(new Delete(target.number(), target.locator(), keyValues(target)));
  }

  /** Writes and commits the inserts and updates still pending. */
  void flush() {
    try {
      flushInserts();
      for (Batch batch : updates.values()) {
        flushUpdates(batch);
      }
      if (uncommitted > 0) {
        commit();
      }
    } catch (SQLException e) {
      throw failed("write", e);
    }
  }

  /** Runs the deletes kept for this table. */
  void delete() {
    Map<List<Boolean>, Batch> batches = new LinkedHashMap<>();
    try {
      for (Delete delete : deletes) {
        List<Boolean> nulls = delete.key().stream().map(v -> v == null).toList();
        Batch batch = batches.get(nulls);
        if (batch == null) {
          batch = new Batch(connection.prepareStatement(deleteSql(nulls)));
          batches.put(nulls, batch);
        }
        bindRow(batch.statement, 1, delete.locator(), delete.key());
        batch.statement.addBatch();
        batch.rows.add(delete.row());
        if (batch.rows.size() == BATCH) {
          deleted += execute(batch, "delete");
        }
      }
      for (Batch batch : batches.values()) {
        if (!batch.rows.isEmpty()) {
          deleted += execute(batch, "delete");
        }
      }
    } catch (SQLException e) {
      throw failed("delete", e);
    } finally {
      deletes.clear();
      close(batches.values().stream().map(b -> b.statement).toList());
    }
  }

  @Override
  public void close() {
    List<Statement> statements = new ArrayList<>();
    if (inserts != null) {
      statements.add(inserts.statement);
      inserts = null;
    }
    updates.values().forEach(b -> statements.add(b.statement));
    updates.clear();
    close(statements);
  }

  private void close(List<? extends Statement> statements) {
    for (Statement statement : statements) {
      try {
        statement.close();
      } catch (SQLException e) {
        throw failed("write", e);
      }
    }
  }

  private void flushInserts() throws SQLException {
    if (inserts != null && !inserts.rows.isEmpty()) {
      inserted += execute(inserts, "insert");
    }
  }

  private void flushUpdates(Batch batch) throws SQLException {
    if (!batch.rows.isEmpty()) {
      updated += execute(batch, "update");
    }
  }

  private long execute(Batch batch, String operation) throws SQLException {
    int[] counts = batch.statement.executeBatch();
    long changed = 0;
    List<Long> none = new ArrayList<>();
    for (int i = 0; i < counts.length; i++) {
      if (counts[i] == Statement.SUCCESS_NO_INFO) {
        if (!operation.equals("insert")) {
          throw new ConciliumDbException(
              "Table '"
                  + plan.name()
                  + "': the JDBC driver does not report the rows an "
                  + operation
                  + " changes, so the "
                  + operation
                  + " cannot be checked.");
        }
        changed++;
      } else if (counts[i] > 0) {
        changed += counts[i];
      } else if (!operation.equals("insert")) {
        none.add(batch.rows.get(i));
      }
    }
    commit();
    batch.rows.clear();
    if (!none.isEmpty()) {
      missed(operation, none);
    }
    return changed;
  }

  private void committed(int rows) throws SQLException {
    uncommitted += rows;
    if (uncommitted >= BATCH) {
      commit();
    }
  }

  private void commit() throws SQLException {
    connection.commit();
    uncommitted = 0;
  }

  /** Row positions identify the rows: keys may be personal data. */
  private void missed(String operation, List<Long> rows) {
    missed += rows.size();
    log.accept(
        "Table '"
            + plan.name()
            + "': "
            + rows.size()
            + " "
            + operation
            + "(s) affected no row, because the target changed after it was read (target row(s) "
            + String.join(", ", rows.stream().map(String::valueOf).toList())
            + ").");
  }

  private boolean holdsLob(List<Object> values, List<TablePlan.Column> written) {
    for (int i = 0; i < plan.columns().size(); i++) {
      if (values.get(i) instanceof Lob && written.contains(plan.columns().get(i))) {
        return true;
      }
    }
    return false;
  }

  private List<Object> keyValues(Merge.Row target) {
    List<Object> key = new ArrayList<>();
    plan.key().forEach(i -> key.add(target.values().get(i)));
    return key;
  }

  private void bindRow(PreparedStatement statement, int index, String locator, List<Object> key)
      throws SQLException {
    index = engine.bindLocator(statement, index, locator);
    for (int i = 0; i < key.size(); i++) {
      if (key.get(i) != null) {
        TablePlan.Column column = plan.columns().get(plan.key().get(i));
        engine.bind(statement, index++, key.get(i), column.target().type());
      }
    }
  }

  private String insertSql() {
    List<TableDescription.Column> columns =
        insertColumns.stream().map(TablePlan.Column::target).toList();
    return "INSERT INTO "
        + table
        + " ("
        + String.join(", ", columns.stream().map(c -> quote(c.name())).toList())
        + ")"
        + engine.insertClause(columns)
        + " VALUES ("
        + String.join(", ", columns.stream().map(c -> engine.placeholder(c.type())).toList())
        + ")";
  }

  private String updateSql(List<Boolean> nulls) {
    return "UPDATE "
        + table
        + " SET "
        + String.join(
            ", ",
            updateColumns.stream()
                .map(c -> quote(c.target().name()) + " = " + engine.placeholder(c.target().type()))
                .toList())
        + where(nulls);
  }

  private String deleteSql(List<Boolean> nulls) {
    return "DELETE FROM " + table + where(nulls);
  }

  /** The locator and the key values read with it. */
  private String where(List<Boolean> nulls) {
    StringBuilder where = new StringBuilder(" WHERE ").append(engine.locatorMatches());
    for (int i = 0; i < nulls.size(); i++) {
      TableDescription.Column column = plan.columns().get(plan.key().get(i)).target();
      where.append(" AND ");
      where.append(
          nulls.get(i)
              ? quote(column.name()) + " IS NULL"
              : engine.keyMatches(column.type(), quote(column.name())));
    }
    return where.toString();
  }

  private ConciliumDbException failed(String operation, SQLException e) {
    return new ConciliumDbException(
        "Table '"
            + plan.name()
            + "': "
            + operation
            + " on the target failed: "
            + SqlErrors.describe(engine, e)
            + ".");
  }
}
