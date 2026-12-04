package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ColumnType;
import java.util.List;
import java.util.Optional;

/**
 * A table as its engine's data dictionary describes it.
 *
 * @param schema the schema, exactly as in the data dictionary
 * @param name the table, exactly as in the data dictionary
 * @param columns the columns, in their declared order
 * @param primaryKey the primary key columns in key order; empty when there is none
 */
public record TableDescription(
    String schema, String name, List<Column> columns, List<String> primaryKey) {

  public TableDescription {
    columns = List.copyOf(columns);
    primaryKey = List.copyOf(primaryKey);
  }

  /** The column named exactly {@code name}. */
  public Optional<Column> column(String name) {
    return columns.stream().filter(c -> c.name().equals(name)).findFirst();
  }

  /**
   * A column.
   *
   * @param name exactly as in the data dictionary
   * @param type what it stores
   * @param nullable whether it accepts {@code NULL}
   * @param generated whether its value is computed by the database (never written)
   * @param unsupported why ConciliumDb cannot read or write it, or {@code null} when it can; such a
   *     column must be excluded
   * @param keyUnsupported why it cannot be a key column (README.md > "Key order"), or {@code null}
   *     when it can
   */
  public record Column(
      String name,
      ColumnType type,
      boolean nullable,
      boolean generated,
      String unsupported,
      String keyUnsupported) {}
}
