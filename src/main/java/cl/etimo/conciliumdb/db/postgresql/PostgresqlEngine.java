package cl.etimo.conciliumdb.db.postgresql;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Dictionary;
import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.References;
import cl.etimo.conciliumdb.db.SqlLiterals;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.TableDescription;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.OffsetDateTime;
import java.time.OffsetTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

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
          + " a.attnotnull, a.attgenerated <> '' AS generated, a.attidentity AS identity"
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

  /** The schema named like the user: {@code search_path} could reach a table of another user. */
  @Override
  public String markerSchema(Connection connection) throws SQLException {
    return connection.getMetaData().getUserName();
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
                      encoding)
                  .withIdentity(identity(rows.getString("identity"))));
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

  /** {@code attidentity}: {@code a} always, {@code d} by default, empty when not an identity. */
  private static TableDescription.Identity identity(String attidentity) {
    if ("a".equals(attidentity)) {
      return TableDescription.Identity.ALWAYS;
    }
    return "d".equals(attidentity)
        ? TableDescription.Identity.BY_DEFAULT
        : TableDescription.Identity.NONE;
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

  /**
   * A {@code char(n)} key is compared as {@code bpchar}: against a {@code varchar} parameter,
   * PostgreSQL would drop the column's padding and keep the parameter's.
   */
  @Override
  public String keyMatches(ColumnType type, String quotedColumn) {
    if (type.family() == TypeFamily.TEXT && type.fixedLength()) {
      return quotedColumn + " = CAST(? AS bpchar)";
    }
    return DatabaseEngine.super.keyMatches(type, quotedColumn);
  }

  @Override
  public boolean writesAlwaysIdentity() {
    return true;
  }

  @Override
  public String insertClause(List<TableDescription.Column> columns) {
    return columns.stream().anyMatch(c -> c.identity() == TableDescription.Identity.ALWAYS)
        ? " OVERRIDING SYSTEM VALUE"
        : "";
  }

  /**
   * Read from the fields the server sends with an integrity violation, never from the message text,
   * which may quote a value that reads like a name.
   */
  @Override
  public Optional<String> errorSubject(SQLException e) {
    if (e.getSQLState() == null
        || !e.getSQLState().startsWith("23")
        || !(e instanceof PSQLException error)
        || error.getServerErrorMessage() == null) {
      return Optional.empty();
    }
    ServerErrorMessage fields = error.getServerErrorMessage();
    if (fields.getColumn() != null) {
      return Optional.of("column " + fields.getColumn());
    }
    return Optional.ofNullable(fields.getConstraint()).map(name -> "constraint " + name);
  }

  /**
   * The condition of an error of the statement (SQLState class 42), named from its code alone. The
   * server's message is never shown, because a stored value cast to a catalog type ({@code
   * regclass}, {@code regtype}) is quoted by errors of this same class.
   */
  @Override
  public Optional<String> errorCondition(SQLException e) {
    String state = e.getSQLState();
    if (state == null || !state.startsWith("42")) {
      return Optional.empty();
    }
    return Optional.of(
        switch (state) {
          case "42501" -> "insufficient privilege";
          case "42601" -> "syntax error";
          case "42703" -> "undefined column";
          case "42704" -> "undefined object";
          case "42804" -> "datatype mismatch";
          case "42883" -> "undefined function or operator";
          case "42P01" -> "undefined table";
          default -> "syntax error or access rule violation";
        });
  }

  /** {@code timestamptz} and {@code timetz} are read with their offset; they have no literal. */
  @Override
  public Object hookValue(ResultSet rows, int column) throws SQLException {
    String typeName = rows.getMetaData().getColumnTypeName(column);
    if (isTimestampTz(typeName)) {
      return rows.getObject(column, OffsetDateTime.class);
    }
    if ("timetz".equalsIgnoreCase(typeName)) {
      return rows.getObject(column, OffsetTime.class);
    }
    if (isBitString(typeName)) {
      // pgjdbc reads bit(1) as a boolean; its text keeps the bit string
      return rows.getString(column);
    }
    return DatabaseEngine.super.hookValue(rows, column);
  }

  /**
   * The standard literals, except that pgjdbc reports {@code bit(n)} and {@code boolean} both as
   * {@code BIT} (only {@code boolean} gets {@code TRUE}/{@code FALSE}) and {@code timestamptz} as
   * {@code TIMESTAMP} (no literal), and that text holding a backslash is written {@code E'...'}.
   */
  @Override
  public Optional<String> literal(Object value, int jdbcType, String typeName) {
    String name = typeName == null ? "" : typeName.toLowerCase(Locale.ROOT);
    if ((jdbcType == Types.BIT && !name.equals("bool")) || isTimestampTz(name)) {
      return Optional.empty();
    }
    Optional<String> standard = SqlLiterals.standard(value, jdbcType);
    if (standard.isPresent() && value instanceof String text && text.indexOf('\\') >= 0) {
      return Optional.of("E" + SqlLiterals.text(text.replace("\\", "\\\\")));
    }
    return standard;
  }

  /**
   * An escape string {@code E'...'}, a dollar-quoted string ({@code $${} always starts an
   * identifier reference) and a block comment, which nests.
   */
  @Override
  public boolean procedureBody(String sql, int start) {
    return sql.charAt(start) == '$';
  }

  @Override
  public int quotedSectionEnd(String sql, int start) {
    boolean afterName = start > 0 && isNamePart(sql.charAt(start - 1));
    char c = sql.charAt(start);
    if (sql.startsWith("/*", start)) {
      return nestedCommentEnd(sql, start);
    }
    if (c == '$' && !afterName) {
      return dollarQuotedEnd(sql, start);
    }
    if ((c != 'E' && c != 'e')
        || start + 1 >= sql.length()
        || sql.charAt(start + 1) != '\''
        || afterName) {
      return -1;
    }
    return escapeStringEnd(sql, start + 2);
  }

  private static int nestedCommentEnd(String sql, int start) {
    int depth = 0;
    int i = start;
    while (i < sql.length()) {
      if (sql.startsWith("/*", i)) {
        depth++;
        i += 2;
      } else if (sql.startsWith("*/", i)) {
        i += 2;
        if (--depth == 0) {
          return i;
        }
      } else {
        i++;
      }
    }
    return UNTERMINATED;
  }

  private static int dollarQuotedEnd(String sql, int start) {
    int i = start + 1;
    if (i < sql.length() && (Character.isLetter(sql.charAt(i)) || sql.charAt(i) == '_')) {
      while (i < sql.length() && isNamePart(sql.charAt(i)) && sql.charAt(i) != '$') {
        i++;
      }
    }
    if (i >= sql.length()
        || sql.charAt(i) != '$'
        || (i == start + 1 && sql.startsWith("$${", start))) {
      return -1;
    }
    String delimiter = sql.substring(start, i + 1);
    int end = sql.indexOf(delimiter, i + 1);
    return end < 0 ? UNTERMINATED : end + delimiter.length();
  }

  private static int escapeStringEnd(String sql, int from) {
    int i = from;
    while (i < sql.length()) {
      char d = sql.charAt(i);
      if (d == '\\') {
        i += 2;
      } else if (d == '\'' && i + 1 < sql.length() && sql.charAt(i + 1) == '\'') {
        i += 2;
      } else if (d == '\'') {
        return i + 1;
      } else {
        i++;
      }
    }
    return UNTERMINATED;
  }

  private static boolean isNamePart(char c) {
    return Character.isLetterOrDigit(c) || c == '_' || c == '$';
  }

  /**
   * An enum and a bit string are sent untyped ({@code OTHER}) so the server takes the column's
   * type: pgjdbc would bind them as {@code varchar} and {@code boolean}.
   */
  @Override
  public void bindHookValue(
      PreparedStatement statement, int index, Object value, int jdbcType, String typeName)
      throws SQLException {
    if (isEnum(jdbcType, typeName) || isBitString(typeName)) {
      statement.setObject(index, value, Types.OTHER);
    } else {
      DatabaseEngine.super.bindHookValue(statement, index, value, jdbcType, typeName);
    }
  }

  /** The names pgjdbc reports for character columns; any other {@code VARCHAR} is an enum. */
  private static final Set<String> TEXT_TYPES = Set.of("varchar", "text", "bpchar", "char", "name");

  private static boolean isEnum(int sqlType, String typeName) {
    return sqlType == Types.VARCHAR
        && typeName != null
        && !TEXT_TYPES.contains(typeName.toLowerCase(Locale.ROOT));
  }

  private static boolean isBitString(String typeName) {
    return "bit".equalsIgnoreCase(typeName) || "varbit".equalsIgnoreCase(typeName);
  }

  private static boolean isTimestampTz(String typeName) {
    return "timestamptz".equalsIgnoreCase(typeName);
  }

  private static String single(Connection connection, String sql) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      rows.next();
      return rows.getString(1);
    }
  }

  /**
   * A foreign key is enforced on deletes by its internal delete trigger on the referenced table
   * (for a partitioned table, on its partitions, under the constraints cloned from it). It counts
   * when one of them fires in this session: {@code ALTER TABLE ... DISABLE TRIGGER ALL} disables
   * them ({@code D}); {@code O} fires unless {@code session_replication_role} is {@code replica},
   * {@code R} only then, {@code A} always. A key {@code NOT ENFORCED} has no trigger.
   *
   * <p>The keys read are those referencing the table or a partitioned table it is a partition of.
   * Each is returned with the constraints cloned from it, each naming its own referencing table, so
   * that a case naming a partition of the referencing table finds it.
   */
  @Override
  public List<Reference> enforcedReferences(Connection connection, StoredTable table)
      throws SQLException {
    String sql =
        "WITH RECURSIVE target (oid) AS ("
            + " SELECT pc.oid FROM pg_class pc JOIN pg_namespace pn ON pn.oid = pc.relnamespace"
            + " WHERE pn.nspname = ? AND pc.relname = ?),"
            // the table and, for a partition, the partitioned tables above it
            + " referenced (oid) AS ("
            + " SELECT oid FROM target"
            + " UNION SELECT a.relid FROM target CROSS JOIN LATERAL pg_partition_ancestors(target.oid) a),"
            + " fk (root, oid) AS ("
            + " SELECT con.oid, con.oid FROM pg_constraint con"
            + " WHERE con.contype = 'f' AND con.conparentid = 0"
            + " AND con.confrelid IN (SELECT oid FROM referenced)"
            + " UNION ALL"
            + " SELECT fk.root, d.oid FROM pg_constraint d JOIN fk ON d.conparentid = fk.oid),"
            + " enforced AS ("
            + " SELECT DISTINCT fk.root FROM fk JOIN pg_trigger t ON t.tgconstraint = fk.oid"
            + " WHERE (t.tgtype & 8) <> 0"
            + " AND (t.tgenabled = 'A'"
            + " OR t.tgenabled = 'O' AND current_setting('session_replication_role') <> 'replica'"
            + " OR t.tgenabled = 'R' AND current_setting('session_replication_role') = 'replica'))"
            + " SELECT cn.nspname, cc.relname, con.conname, con.confdeltype, ca.attname, pa.attname"
            // every constraint of the tree, so that a partition of the referencing table is named
            + " FROM enforced e JOIN fk ON fk.root = e.root JOIN pg_constraint con ON con.oid = fk.oid"
            + " JOIN pg_class cc ON cc.oid = con.conrelid"
            + " JOIN pg_namespace cn ON cn.oid = cc.relnamespace"
            + " CROSS JOIN LATERAL unnest(con.conkey, con.confkey) WITH ORDINALITY"
            + " AS k (child, parent, n)"
            + " JOIN pg_attribute ca ON ca.attrelid = con.conrelid AND ca.attnum = k.child"
            + " JOIN pg_attribute pa ON pa.attrelid = con.confrelid AND pa.attnum = k.parent"
            + " ORDER BY cn.nspname, cc.relname, con.conname, k.n";
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, table.schema());
      statement.setString(2, table.name());
      try (ResultSet rs = statement.executeQuery()) {
        return References.read(rs, "c");
      }
    }
  }
}
