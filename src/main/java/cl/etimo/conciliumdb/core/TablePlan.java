package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.TableDescription;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * A validated table (README.md > "Validation"): which source column goes into which target column,
 * which of them form the key and which are written.
 *
 * @param name the source table, for messages
 * @param columns the synchronized column pairs, in the order both reads return them
 * @param key positions in {@code columns} of the key columns, in key order
 * @param uniqueKey whether the key is the source's primary key
 * @param untouched target columns that are neither compared nor written
 */
public record TablePlan(
    String name,
    String sourceSchema,
    String sourceTable,
    String targetSchema,
    String targetTable,
    List<Column> columns,
    List<Integer> key,
    boolean uniqueKey,
    boolean delete,
    String where,
    String targetWhere,
    String hint,
    String targetHint,
    List<String> untouched) {

  /**
   * A column pair, whose target an insert writes; computed target columns are left out.
   *
   * @param updated whether an update sets it (not a key or {@code GENERATED ALWAYS} identity
   *     column)
   * @param conversion the declared conversion, or {@code null}
   */
  public record Column(
      TableDescription.Column source,
      TableDescription.Column target,
      boolean updated,
      boolean key,
      ColumnConversion conversion) {}

  /** The target table name of {@code table} (README.md > "Names across engines"). */
  public static String targetName(TablesConfig config, TablesConfig.Table table) {
    return table.targetName() != null ? table.targetName() : config.nameCase().apply(table.name());
  }

  /** Checks {@code table} against both descriptions; fails naming the table and the reason. */
  public static TablePlan of(
      TablesConfig config,
      TablesConfig.Table table,
      DatabaseEngine targetEngine,
      TableDescription source,
      TableDescription target) {
    String name = table.name();
    for (String column : table.exclude()) {
      require(source.column(column).isPresent(), name, "'exclude' names " + absent(column));
    }
    for (Map.Entry<String, String> mapping : table.columns().entrySet()) {
      require(
          source.column(mapping.getKey()).isPresent(),
          name,
          "'columns' names " + absent(mapping.getKey()));
      require(
          !table.exclude().contains(mapping.getKey()),
          name,
          "column '" + mapping.getKey() + "' is both mapped and excluded");
    }

    boolean declared = table.key() != null;
    List<String> keyNames = declared ? table.key() : source.primaryKey();
    require(
        !keyNames.isEmpty(),
        name,
        "the source has no primary key, so the tables file must declare a 'key'");
    for (String column : keyNames) {
      require(source.column(column).isPresent(), name, "the key names " + absent(column));
      require(!table.exclude().contains(column), name, "key column '" + column + "' is excluded");
    }

    for (String column : table.conversions().keySet()) {
      require(source.column(column).isPresent(), name, "'conversions' names " + absent(column));
      require(
          !table.exclude().contains(column),
          name,
          "column '" + column + "' is both converted and excluded");
      require(
          !keyNames.contains(column),
          name,
          "'conversions' names the key column '"
              + column
              + "', and key columns are never"
              + " converted");
    }

    List<Column> columns = new ArrayList<>();
    Set<String> mapped = new HashSet<>();
    for (TableDescription.Column from : source.columns()) {
      if (table.exclude().contains(from.name())) {
        continue;
      }
      String targetName = table.columns().get(from.name());
      if (targetName == null) {
        targetName = config.nameCase().apply(from.name());
      }
      TableDescription.Column to = target.column(targetName).orElse(null);
      require(
          to != null,
          name,
          "source column '" + from.name() + "' has no target column '" + targetName + "'");
      require(
          mapped.add(targetName),
          name,
          "two source columns land on the target column '" + targetName + "'");
      boolean isKey = keyNames.contains(from.name());
      // a computed target column is never written, so there is nothing to compare either
      require(
          !isKey || !to.generated(),
          name,
          "key column '"
              + to.name()
              + "' is computed by the target, which cannot be given the source's value; declare"
              + " another 'key'");
      ColumnConversion conversion = table.conversions().get(from.name());
      if (to.generated()) {
        require(
            conversion == null,
            name,
            "'conversions' names '"
                + from.name()
                + "', whose target column is computed and never written");
        continue;
      }
      checkPair(name, from, to, conversion);
      require(
          to.identity() != TableDescription.Identity.ALWAYS || targetEngine.writesAlwaysIdentity(),
          name,
          "target column '"
              + to.name()
              + "' is a GENERATED ALWAYS identity, which cannot be written; exclude it");
      boolean updated = !isKey && to.identity() != TableDescription.Identity.ALWAYS;
      columns.add(new Column(from, to, updated, isKey, conversion));
    }

    List<Integer> key = new ArrayList<>();
    for (String keyName : keyNames) {
      int position = position(columns, keyName);
      Column column = columns.get(position);
      requireKey(name, column.source(), "source");
      requireKey(name, column.target(), "target");
      TypeConversions.keyMismatch(column.source().type(), column.target().type())
          .ifPresent(
              reason -> {
                throw failed(name, "key column '" + keyName + "': " + reason);
              });
      require(
          declared || !column.target().nullable(),
          name,
          "key column '"
              + column.target().name()
              + "' accepts NULL on the target; declare the 'key' if that is intended");
      key.add(position);
    }

    List<String> untouched =
        target.columns().stream()
            .filter(c -> !c.generated())
            .map(TableDescription.Column::name)
            .filter(c -> columns.stream().noneMatch(pair -> pair.target().name().equals(c)))
            .toList();
    return new TablePlan(
        name,
        source.schema(),
        source.name(),
        target.schema(),
        target.name(),
        List.copyOf(columns),
        List.copyOf(key),
        !declared || Set.copyOf(keyNames).equals(Set.copyOf(source.primaryKey())),
        table.delete(),
        table.where(),
        table.targetWhere() != null ? table.targetWhere() : table.where(),
        table.hint(),
        table.targetHint(),
        untouched);
  }

  private static void checkPair(
      String table,
      TableDescription.Column source,
      TableDescription.Column target,
      ColumnConversion conversion) {
    require(
        source.unsupported() == null,
        table,
        "source column '" + source.name() + "': " + source.unsupported() + "; exclude it");
    require(
        target.unsupported() == null,
        table,
        "target column '" + target.name() + "': " + target.unsupported() + "; exclude it");
    (conversion == null
            ? TypeConversions.unsupported(source.type(), target.type())
            : conversion.unsupported(source.type(), target.type()))
        .ifPresent(
            reason -> {
              throw failed(
                  table,
                  "column '"
                      + source.name()
                      + "' ("
                      + source.type().describe()
                      + ") cannot go into '"
                      + target.name()
                      + "' ("
                      + target.type().describe()
                      + "): "
                      + reason);
            });
  }

  private static void requireKey(String table, TableDescription.Column column, String side) {
    require(
        column.keyUnsupported() == null,
        table,
        side + " column '" + column.name() + "' cannot be a key: " + column.keyUnsupported());
  }

  private static int position(List<Column> columns, String source) {
    for (int i = 0; i < columns.size(); i++) {
      if (columns.get(i).source().name().equals(source)) {
        return i;
      }
    }
    throw new IllegalStateException("key column not planned");
  }

  private static String absent(String column) {
    return "'" + column + "', which the source table does not have";
  }

  private static void require(boolean condition, String table, String reason) {
    if (!condition) {
      throw failed(table, reason);
    }
  }

  private static ConciliumDbException failed(String table, String reason) {
    return new ConciliumDbException("Table '" + table + "': " + reason + ".");
  }
}
