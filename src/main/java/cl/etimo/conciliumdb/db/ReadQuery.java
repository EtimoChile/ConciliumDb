package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import java.util.ArrayList;
import java.util.List;

/**
 * The ordered read of one side of a table (README.md > "How the merge works", DEC-005): {@code
 * SELECT <columns> [, <locator>] FROM <table> [WHERE <where>] ORDER BY <key> NULLS FIRST}, with the
 * side's optimizer hint placed by its engine (DEC-017). Names are double-quoted exactly as written
 * (DEC-012); {@code where} and {@code hint} are sent as written.
 */
public final class ReadQuery {

  private ReadQuery() {}

  /** {@code name} as a double-quoted SQL identifier, embedded quotes doubled. */
  public static String quote(String name) {
    return '"' + name.replace("\"", "\"\"") + '"';
  }

  /**
   * Fails when an optimizer hint holds {@code /*} or {@code * /}, which would end its comment or
   * open another (README.md > "Validation").
   *
   * @param field {@code hint} or {@code targetHint}, for the message
   */
  public static void requireHint(String hint, String field, String table) {
    if (hint != null && (hint.contains("/*") || hint.contains("*/"))) {
      throw new ConciliumDbException(
          "The '"
              + field
              + "' of table '"
              + table
              + "' contains '/*' or '*/': write the hint without its '/*+ */' delimiters.");
    }
  }

  /**
   * The read statement.
   *
   * @param schema schema, or {@code null} for the session's current one
   * @param columns the columns to read, in the order the result returns them
   * @param key the key columns, in key order
   * @param where condition sent as written, or {@code null} for the whole table
   * @param hint optimizer hint without delimiters, or {@code null}
   * @param withLocator whether the row locator is read after the columns (the target side)
   */
  public static String sql(
      DatabaseEngine engine,
      String schema,
      String table,
      List<TableDescription.Column> columns,
      List<TableDescription.Column> key,
      String where,
      String hint,
      boolean withLocator) {
    requireHint(hint, "hint", table);
    List<String> select = new ArrayList<>();
    for (TableDescription.Column column : columns) {
      select.add(engine.selectExpression(column.type(), quote(column.name())));
    }
    if (withLocator) {
      select.add(engine.locator());
    }
    List<String> order = new ArrayList<>();
    for (TableDescription.Column column : key) {
      order.add(engine.keyOrderExpression(column.type(), quote(column.name())) + " NULLS FIRST");
    }
    StringBuilder sql =
        new StringBuilder("SELECT ")
            .append(String.join(", ", select))
            .append(" FROM ")
            .append(schema == null ? "" : quote(schema) + ".")
            .append(quote(table));
    if (where != null && !where.isBlank()) {
      // the line break keeps a trailing '--' comment of the condition from hiding the parenthesis
      sql.append(" WHERE (").append(where).append("\n)");
    }
    sql.append(" ORDER BY ").append(String.join(", ", order));
    String statement = sql.toString();
    return hint == null || hint.isBlank() ? statement : engine.withHint(statement, hint);
  }
}
