package cl.etimo.conciliumdb.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Data dictionary reads shared by the engines, through standard JDBC. */
public final class Dictionary {

  private Dictionary() {}

  /** The primary key columns of a table, in key order; empty when it has none. */
  public static List<String> primaryKey(Connection connection, String schema, String table)
      throws SQLException {
    Map<Integer, String> columns = new TreeMap<>();
    try (ResultSet keys = connection.getMetaData().getPrimaryKeys(null, schema, table)) {
      while (keys.next()) {
        columns.put(keys.getInt("KEY_SEQ"), keys.getString("COLUMN_NAME"));
      }
    }
    return new ArrayList<>(columns.values());
  }

  /** An integer column of the current row, or {@code null}. */
  public static Integer integer(ResultSet rows, String column) throws SQLException {
    int value = rows.getInt(column);
    return rows.wasNull() ? null : value;
  }
}
