package cl.etimo.conciliumdb;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Dictionary;
import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.TableDescription;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Test double of the database layer: the engine contract over an in-memory H2 database, so the
 * commands run end to end without a server.
 */
class H2Engine implements DatabaseEngine {

  private Runnable beforeFirstLocatorWrite;

  /** Runs {@code action} once, before the first update or delete reaches the target. */
  H2Engine beforeFirstLocatorWrite(Runnable action) {
    this.beforeFirstLocatorWrite = action;
    return this;
  }

  @Override
  public String name() {
    return "postgresql";
  }

  @Override
  public Optional<TableDescription> describe(Connection connection, String schema, String table)
      throws SQLException {
    String namespace = schema != null ? schema : connection.getSchema();
    List<TableDescription.Column> columns = new ArrayList<>();
    try (PreparedStatement statement =
        connection.prepareStatement(
            "SELECT COLUMN_NAME, DATA_TYPE, IS_NULLABLE, IS_GENERATED, IDENTITY_GENERATION"
                + " FROM INFORMATION_SCHEMA.COLUMNS"
                + " WHERE TABLE_SCHEMA = ? AND TABLE_NAME = ? ORDER BY ORDINAL_POSITION")) {
      statement.setString(1, namespace);
      statement.setString(2, table);
      try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
          ColumnType type = type(rows.getString(2));
          TableDescription.Column column =
              new TableDescription.Column(
                  rows.getString(1),
                  type,
                  "YES".equals(rows.getString(3)),
                  "ALWAYS".equals(rows.getString(4)),
                  null,
                  type.lob() ? "a LOB cannot be a key" : null);
          String identity = rows.getString(5);
          if (identity != null) {
            column =
                column.withIdentity(
                    identity.equals("ALWAYS")
                        ? TableDescription.Identity.ALWAYS
                        : TableDescription.Identity.BY_DEFAULT);
          }
          columns.add(column);
        }
      }
    }
    return columns.isEmpty()
        ? Optional.empty()
        : Optional.of(
            new TableDescription(
                namespace, table, columns, Dictionary.primaryKey(connection, namespace, table)));
  }

  private static ColumnType type(String name) {
    return switch (name) {
      case "INTEGER", "BIGINT" ->
          ColumnType.of("postgresql", name, TypeFamily.EXACT_NUMBER, Types.NUMERIC)
              .withNumber(0, 0);
      case "CHARACTER VARYING" -> ColumnType.of("postgresql", name, TypeFamily.TEXT, Types.VARCHAR);
      case "CHARACTER" ->
          ColumnType.of("postgresql", name, TypeFamily.TEXT, Types.CHAR).withFixedLength(true);
      case "CHARACTER LARGE OBJECT" ->
          ColumnType.of("postgresql", name, TypeFamily.TEXT, Types.CLOB).withLob(true);
      case "BOOLEAN" -> ColumnType.of("postgresql", name, TypeFamily.BOOLEAN, Types.BOOLEAN);
      case "TIMESTAMP" ->
          ColumnType.of("postgresql", name, TypeFamily.DATE_TIME, Types.TIMESTAMP)
              .withTemporal(6, false);
      case "TIMESTAMP WITH TIME ZONE" ->
          ColumnType.of(
                  "postgresql", name, TypeFamily.DATE_TIME_ZONE, Types.TIMESTAMP_WITH_TIMEZONE)
              .withTemporal(6, false);
      case "BINARY VARYING" ->
          ColumnType.of("postgresql", name, TypeFamily.BINARY, Types.VARBINARY);
      case "BINARY LARGE OBJECT" ->
          ColumnType.of("postgresql", name, TypeFamily.BINARY, Types.BLOB).withLob(true);
      default -> throw new IllegalArgumentException("unsupported test type " + name);
    };
  }

  @Override
  public String keyOrderExpression(ColumnType type, String quotedColumn) {
    return quotedColumn;
  }

  @Override
  public Comparator<Object> keyComparator(ColumnType type) {
    return switch (type.family()) {
      case TEXT -> KeyOrder.CODE_POINTS;
      case EXACT_NUMBER -> KeyOrder.NUMBERS;
      default -> KeyOrder.NATURAL;
    };
  }

  @Override
  public List<Reference> enforcedReferences(Connection connection, StoredTable table)
      throws SQLException {
    List<Reference> references = new ArrayList<>();
    Map<String, Reference> byName = new LinkedHashMap<>();
    Map<String, List<String>> columns = new LinkedHashMap<>();
    Map<String, List<String>> referenced = new LinkedHashMap<>();
    try (ResultSet keys =
        connection.getMetaData().getExportedKeys(null, table.schema(), table.name())) {
      while (keys.next()) {
        String id = keys.getString("FKTABLE_SCHEM") + "." + keys.getString("FK_NAME");
        byName.putIfAbsent(
            id,
            new Reference(
                new StoredTable(keys.getString("FKTABLE_SCHEM"), keys.getString("FKTABLE_NAME")),
                keys.getInt("DELETE_RULE") == DatabaseMetaData.importedKeyCascade,
                List.of(),
                List.of()));
        columns.computeIfAbsent(id, k -> new ArrayList<>()).add(keys.getString("FKCOLUMN_NAME"));
        referenced.computeIfAbsent(id, k -> new ArrayList<>()).add(keys.getString("PKCOLUMN_NAME"));
      }
    }
    byName.forEach(
        (id, r) ->
            references.add(
                new Reference(r.child(), r.cascade(), columns.get(id), referenced.get(id))));
    return references;
  }

  @Override
  public String locator() {
    return "CAST(_ROWID_ AS VARCHAR)";
  }

  @Override
  public String locatorMatches() {
    return "_ROWID_ = CAST(? AS BIGINT)";
  }

  @Override
  public int bindLocator(PreparedStatement statement, int index, String locator)
      throws SQLException {
    if (beforeFirstLocatorWrite != null) {
      Runnable action = beforeFirstLocatorWrite;
      beforeFirstLocatorWrite = null;
      action.run();
    }
    return DatabaseEngine.super.bindLocator(statement, index, locator);
  }

  @Override
  public String withHint(String select, String hint) {
    return select;
  }
}
