package cl.etimo.conciliumdb.db.postgresql;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Dictionary;
import cl.etimo.conciliumdb.db.TableDescription;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** PostgreSQL profile of the engine contract. */
public final class PostgresqlEngine implements DatabaseEngine {

  /**
   * Columns with their type and, for a domain, the type and modifier of its underlying base type:
   * the domain chain (a domain over a domain) is followed to its end, keeping the outermost
   * modifier that is set, as PostgreSQL's {@code getBaseTypeAndTypmod} does.
   */
  private static final String DESCRIBE =
      "SELECT a.attname, format_type(a.atttypid, a.atttypmod) AS full_type,"
          + " base.typname AS base_type, base.modifier,"
          + " a.attnotnull, a.attgenerated <> '' AS generated"
          + " FROM pg_catalog.pg_attribute a"
          + " JOIN pg_catalog.pg_class c ON c.oid = a.attrelid"
          + " JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace"
          + " CROSS JOIN LATERAL ("
          + "WITH RECURSIVE chain(type_oid, modifier) AS ("
          + "SELECT a.atttypid, a.atttypmod"
          + " UNION ALL"
          + " SELECT d.typbasetype,"
          + " CASE WHEN chain.modifier >= 0 THEN chain.modifier ELSE d.typtypmod END"
          + " FROM chain JOIN pg_catalog.pg_type d ON d.oid = chain.type_oid"
          + " WHERE d.typtype = 'd')"
          + " SELECT t.typname, chain.modifier"
          + " FROM chain JOIN pg_catalog.pg_type t ON t.oid = chain.type_oid"
          + " WHERE t.typtype <> 'd') base"
          + " WHERE n.nspname = ? AND c.relname = ? AND a.attnum > 0 AND NOT a.attisdropped"
          + " ORDER BY a.attnum";

  @Override
  public String name() {
    return "postgresql";
  }

  @Override
  public Optional<TableDescription> describe(Connection connection, String schema, String table)
      throws SQLException {
    String namespace = schema != null ? schema : single(connection, "SELECT current_schema()");
    String encoding = single(connection, "SELECT current_setting('server_encoding')");
    List<TableDescription.Column> columns = new ArrayList<>();
    try (PreparedStatement statement = connection.prepareStatement(DESCRIBE)) {
      statement.setString(1, namespace);
      statement.setString(2, table);
      try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
          columns.add(
              column(
                  rows.getString("attname"),
                  rows.getString("full_type"),
                  rows.getString("base_type"),
                  rows.getInt("modifier"),
                  !rows.getBoolean("attnotnull"),
                  rows.getBoolean("generated"),
                  encoding));
        }
      }
    }
    if (columns.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new TableDescription(
            namespace, table, columns, Dictionary.primaryKey(connection, namespace, table)));
  }

  /**
   * A column from its catalog row.
   *
   * @param fullType {@code format_type} of the column's type, modifiers included
   * @param baseType {@code typname} of the type, or of the base type of a domain
   * @param modifier the type modifier ({@code atttypmod}), {@code -1} when none
   * @param encoding the database's {@code server_encoding}
   */
  public static TableDescription.Column column(
      String name,
      String fullType,
      String baseType,
      int modifier,
      boolean nullable,
      boolean generated,
      String encoding) {
    ColumnType type =
        switch (baseType) {
          case "bpchar", "varchar", "text" ->
              // a character the encoding cannot hold is rejected by PostgreSQL itself
              ColumnType.of(
                      "postgresql",
                      fullType,
                      TypeFamily.TEXT,
                      baseType.equals("bpchar") ? Types.CHAR : Types.VARCHAR)
                  .withFixedLength(baseType.equals("bpchar"))
                  // varchar(n) drops the trailing blanks beyond n silently (excess characters
                  // other than blanks are rejected); the modifier is n + 4
                  .withMaxLength(baseType.equals("varchar") && modifier > 4 ? modifier - 4 : 0)
                  .withCharacterSet(encoding, null);
          case "int2", "int4", "int8" ->
              // an out-of-range value is rejected by PostgreSQL itself; a fraction would be rounded
              ColumnType.of("postgresql", fullType, TypeFamily.EXACT_NUMBER, Types.NUMERIC)
                  .withNumber(0, 0);
          case "numeric" -> numeric(fullType, modifier);
          case "float4" ->
              ColumnType.of("postgresql", fullType, TypeFamily.FLOATING_POINT, Types.REAL)
                  .withSingle(true);
          case "float8" ->
              ColumnType.of("postgresql", fullType, TypeFamily.FLOATING_POINT, Types.DOUBLE);
          case "date" ->
              ColumnType.of("postgresql", fullType, TypeFamily.DATE_TIME, Types.DATE)
                  .withTemporal(0, true);
          case "timestamp" ->
              ColumnType.of("postgresql", fullType, TypeFamily.DATE_TIME, Types.TIMESTAMP)
                  .withTemporal(modifier < 0 ? 6 : modifier, false);
          case "timestamptz" ->
              ColumnType.of(
                      "postgresql",
                      fullType,
                      TypeFamily.DATE_TIME_ZONE,
                      Types.TIMESTAMP_WITH_TIMEZONE)
                  .withTemporal(modifier < 0 ? 6 : modifier, false);
          case "bytea" -> ColumnType.of("postgresql", fullType, TypeFamily.BINARY, Types.BINARY);
          case "bool" -> ColumnType.of("postgresql", fullType, TypeFamily.BOOLEAN, Types.BOOLEAN);
          default ->
              ColumnType.of("postgresql", fullType, TypeFamily.ENGINE_SPECIFIC, Types.VARCHAR);
        };
    return new TableDescription.Column(name, type, nullable, generated, null, keyUnsupported(type));
  }

  /**
   * {@code numeric(p,s)}: the modifier holds the precision in its high 16 bits and the scale, which
   * may be negative since PostgreSQL 15, in its low 11 bits, both after a 4-byte header.
   */
  private static ColumnType numeric(String fullType, int modifier) {
    ColumnType type = ColumnType.of("postgresql", fullType, TypeFamily.EXACT_NUMBER, Types.NUMERIC);
    if (modifier < 4) {
      return type;
    }
    int bits = modifier - 4;
    int precision = (bits >> 16) & 0xffff;
    int scale = ((bits & 0x7ff) ^ 1024) - 1024;
    return type.withNumber(precision, scale);
  }

  private static String keyUnsupported(ColumnType type) {
    return switch (type.family()) {
      case EXACT_NUMBER, DATE_TIME, DATE_TIME_ZONE, BINARY -> null;
      case TEXT ->
          "UTF8".equals(type.characterSet())
              ? null
              : "a text key needs a UTF8 database, whose \"C\" collation is Unicode code point"
                  + " order, and this database's encoding is "
                  + type.characterSet();
      default ->
          type.typeName()
              + " cannot be a key column (binary floating point, boolean, interval, json, array"
              + " and other engine-specific types cannot)";
    };
  }

  /** Text by its {@code "C"} collation, which on UTF8 is code point order. */
  @Override
  public String keyOrderExpression(ColumnType type, String quotedColumn) {
    return type.family() == TypeFamily.TEXT ? quotedColumn + " COLLATE \"C\"" : quotedColumn;
  }

  /** {@code char(n)} compares ignoring its trailing blanks, as PostgreSQL does. */
  @Override
  public Comparator<Object> keyComparator(ColumnType type) {
    return switch (type.family()) {
      case TEXT -> type.fixedLength() ? KeyOrder.TRAILING_BLANKS_IGNORED : KeyOrder.CODE_POINTS;
      case EXACT_NUMBER -> KeyOrder.NUMBERS;
      case BINARY -> KeyOrder.BYTES;
      default -> KeyOrder.NATURAL;
    };
  }

  /**
   * {@code numeric} is read as text first: it may hold {@code NaN} and the infinities, which no
   * exact number of the canonical model (nor any Oracle {@code NUMBER}) holds.
   */
  @Override
  public Object read(ResultSet rows, int index, ColumnType type) throws SQLException {
    if (type.family() == TypeFamily.EXACT_NUMBER) {
      String text = rows.getString(index);
      if (text == null) {
        return null;
      }
      if (text.equals("NaN") || text.endsWith("Infinity")) {
        throw new ValueException("the number is NaN or an infinity, which ConciliumDb cannot hold");
      }
      return new BigDecimal(text);
    }
    return DatabaseEngine.super.read(rows, index, type);
  }

  /** An engine-specific value is written from its text form, cast to the column's type. */
  @Override
  public String placeholder(ColumnType type) {
    return type.family() == TypeFamily.ENGINE_SPECIFIC ? "CAST(? AS " + type.typeName() + ")" : "?";
  }

  /**
   * The physical table and the {@code ctid}: the partitions of a partitioned table and the children
   * of an inherited one each have their own {@code ctid}s.
   */
  @Override
  public String locator() {
    return "tableoid::text || '/' || ctid::text";
  }

  /** The {@code ctid} first, so that the database fetches the row by it (a TID scan). */
  @Override
  public String locatorMatches() {
    return "ctid = CAST(? AS tid) AND tableoid = CAST(? AS oid)";
  }

  @Override
  public int bindLocator(PreparedStatement statement, int index, String locator)
      throws SQLException {
    int slash = locator.indexOf('/');
    statement.setString(index, locator.substring(slash + 1));
    statement.setString(index + 1, locator.substring(0, slash));
    return index + 2;
  }

  /**
   * Before the statement, where pg_hint_plan reads it; without that extension it is an ordinary
   * comment.
   */
  @Override
  public String withHint(String select, String hint) {
    return "/*+ " + hint + " */ " + select;
  }

  private static String single(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      rows.next();
      return rows.getString(1);
    }
  }
}
