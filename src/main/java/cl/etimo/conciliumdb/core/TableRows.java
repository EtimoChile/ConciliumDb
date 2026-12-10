package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.TableDescription;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;

/** The ordered stream of one side of a table. */
final class TableRows implements Iterator<Merge.Row>, AutoCloseable {

  private static final int FETCH_SIZE = 500;

  private final TablePlan plan;
  private final DatabaseEngine engine;
  private final boolean source;
  private final Statement statement;
  private final ResultSet rows;
  private long number;
  private Boolean pending;

  private TableRows(
      TablePlan plan, DatabaseEngine engine, boolean source, Statement statement, ResultSet rows) {
    this.plan = plan;
    this.engine = engine;
    this.source = source;
    this.statement = statement;
    this.rows = rows;
  }

  static TableRows open(
      Connection connection, TablePlan plan, DatabaseEngine engine, boolean source) {
    List<TableDescription.Column> columns = new ArrayList<>();
    plan.columns().forEach(c -> columns.add(source ? c.source() : c.target()));
    List<TableDescription.Column> key = new ArrayList<>();
    plan.key().forEach(i -> key.add(columns.get(i)));
    String sql =
        ReadQuery.sql(
            engine,
            source ? plan.sourceSchema() : plan.targetSchema(),
            source ? plan.sourceTable() : plan.targetTable(),
            columns,
            key,
            source ? plan.where() : plan.targetWhere(),
            source ? plan.hint() : plan.targetHint(),
            !source);
    // a plain statement sends the filter as written: a ? operator is not taken as a placeholder
    Statement statement = null;
    try {
      statement = connection.createStatement();
      statement.setFetchSize(FETCH_SIZE);
      return new TableRows(plan, engine, source, statement, statement.executeQuery(sql));
    } catch (SQLException e) {
      ConciliumDbException failure = failed(plan, engine, source, e);
      if (statement != null) {
        try {
          statement.close();
        } catch (SQLException closing) {
          failure.addSuppressed(closing);
        }
      }
      throw failure;
    }
  }

  @Override
  public boolean hasNext() {
    if (pending == null) {
      try {
        pending = rows.next();
      } catch (SQLException e) {
        throw failed(plan, engine, source, e);
      }
    }
    return pending;
  }

  @Override
  public Merge.Row next() {
    if (!hasNext()) {
      throw new NoSuchElementException();
    }
    pending = null;
    number++;
    List<TablePlan.Column> columns = plan.columns();
    Object[] values = new Object[columns.size()];
    for (int i = 0; i < values.length; i++) {
      TableDescription.Column column = source ? columns.get(i).source() : columns.get(i).target();
      try {
        values[i] = engine.read(rows, i + 1, column.type());
      } catch (ValueException e) {
        throw at(e, column.name());
      } catch (SQLException e) {
        throw failed(plan, engine, source, e);
      }
    }
    Object[] key = new Object[plan.key().size()];
    for (int i = 0; i < key.length; i++) {
      TablePlan.Column column = columns.get(plan.key().get(i));
      Object value = values[plan.key().get(i)];
      try {
        key[i] =
            source
                ? Values.toTarget(value, column.source().type(), column.target().type())
                : Values.stored(value, column.target().type());
      } catch (ValueException e) {
        throw at(e, source ? column.source().name() : column.target().name());
      }
    }
    String locator = null;
    if (!source) {
      try {
        locator = rows.getString(values.length + 1);
      } catch (SQLException e) {
        throw failed(plan, engine, source, e);
      }
    }
    return new Merge.Row(number, Arrays.asList(key), Arrays.asList(values), locator);
  }

  private ConciliumDbException at(ValueException e, String column) {
    return e.at(plan.name(), column, number, source ? "source" : "target");
  }

  @Override
  public void close() {
    try (statement) {
      rows.close();
    } catch (SQLException e) {
      throw failed(plan, engine, source, e);
    }
  }

  private static ConciliumDbException failed(
      TablePlan plan, DatabaseEngine engine, boolean source, SQLException e) {
    return new ConciliumDbException(
        "Table '"
            + plan.name()
            + "': reading the "
            + (source ? "source" : "target")
            + " failed: "
            + SqlErrors.describe(engine, e)
            + ".");
  }
}
