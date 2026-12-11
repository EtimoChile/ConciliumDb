package cl.etimo.conciliumdb.db.oracle;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.Lob;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Dictionary;
import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.References;
import cl.etimo.conciliumdb.db.SqlLiterals;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.TableDescription;
import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Oracle profile of the engine contract. */
public final class OracleEngine implements DatabaseEngine {

  /** Oracle's JDBC type codes of {@code BINARY_FLOAT} and {@code BINARY_DOUBLE}. */
  static final int BINARY_FLOAT = 100;

  static final int BINARY_DOUBLE = 101;

  /**
   * Text keys longer than this many bytes cannot be ordered by {@code NLSSORT} (its result is a
   * {@code RAW} of at most 2000 bytes under the default {@code MAX_STRING_SIZE}).
   */
  static final int NLSSORT_LIMIT = 2000;

  /** Character sets that store every Unicode character. */
  private static final Set<String> UNICODE = Set.of("AL32UTF8", "UTF8", "AL16UTF16");

  /** Single-byte character sets and their Java charsets. */
  private static final Map<String, String> CHARSETS =
      Map.ofEntries(
          Map.entry("US7ASCII", "US-ASCII"),
          Map.entry("WE8ISO8859P1", "ISO-8859-1"),
          Map.entry("WE8ISO8859P15", "ISO-8859-15"),
          Map.entry("EE8ISO8859P2", "ISO-8859-2"),
          Map.entry("CL8ISO8859P5", "ISO-8859-5"),
          Map.entry("WE8MSWIN1252", "windows-1252"),
          Map.entry("EE8MSWIN1250", "windows-1250"),
          Map.entry("CL8MSWIN1251", "windows-1251"),
          Map.entry("EL8MSWIN1253", "windows-1253"),
          Map.entry("TR8MSWIN1254", "windows-1254"),
          Map.entry("BLT8MSWIN1257", "windows-1257"));

  private static final Pattern TIMESTAMP =
      Pattern.compile("TIMESTAMP\\((\\d)\\)( WITH( LOCAL)? TIME ZONE)?");

  private static final String DESCRIBE =
      "SELECT c.COLUMN_NAME, c.DATA_TYPE, c.DATA_LENGTH, c.DATA_PRECISION, c.DATA_SCALE,"
          + " c.NULLABLE, c.VIRTUAL_COLUMN, i.GENERATION_TYPE FROM ALL_TAB_COLS c"
          + " LEFT JOIN ALL_TAB_IDENTITY_COLS i ON i.OWNER = c.OWNER"
          + " AND i.TABLE_NAME = c.TABLE_NAME AND i.COLUMN_NAME = c.COLUMN_NAME"
          + " WHERE c.OWNER = ? AND c.TABLE_NAME = ? AND c.HIDDEN_COLUMN = 'NO'"
          + " ORDER BY c.COLUMN_ID";

  @Override
  public String name() {
    return "oracle";
  }

  @Override
  public Optional<TableDescription> describe(Connection connection, String schema, String table)
      throws SQLException {
    String owner = schema != null ? schema : currentSchema(connection);
    Map<String, String> charsets = characterSets(connection);
    List<TableDescription.Column> columns = new ArrayList<>();
    try (PreparedStatement statement = connection.prepareStatement(DESCRIBE)) {
      statement.setString(1, owner);
      statement.setString(2, table);
      try (ResultSet rows = statement.executeQuery()) {
        while (rows.next()) {
          columns.add(
              column(
                      rows.getString("COLUMN_NAME"),
                      rows.getString("DATA_TYPE"),
                      rows.getInt("DATA_LENGTH"),
                      Dictionary.integer(rows, "DATA_PRECISION"),
                      Dictionary.integer(rows, "DATA_SCALE"),
                      "Y".equals(rows.getString("NULLABLE")),
                      "YES".equals(rows.getString("VIRTUAL_COLUMN")),
                      charsets.get("NLS_CHARACTERSET"),
                      charsets.get("NLS_NCHAR_CHARACTERSET"))
                  .withIdentity(identity(rows.getString("GENERATION_TYPE"))));
        }
      }
    }
    if (columns.isEmpty()) {
      return Optional.empty();
    }
    return Optional.of(
        new TableDescription(
            owner, table, columns, Dictionary.primaryKey(connection, owner, table)));
  }

  private static TableDescription.Identity identity(String generation) {
    if (generation == null) {
      return TableDescription.Identity.NONE;
    }
    return "ALWAYS".equals(generation)
        ? TableDescription.Identity.ALWAYS
        : TableDescription.Identity.BY_DEFAULT;
  }

  /**
   * A column from its {@code ALL_TAB_COLS} row.
   *
   * @param length {@code DATA_LENGTH}, in bytes
   * @param precision {@code DATA_PRECISION}, or {@code null}
   * @param scale {@code DATA_SCALE}, or {@code null}
   * @param charset the database character set ({@code NLS_CHARACTERSET})
   * @param nationalCharset the national character set ({@code NLS_NCHAR_CHARACTERSET})
   */
  public static TableDescription.Column column(
      String name,
      String dataType,
      int length,
      Integer precision,
      Integer scale,
      boolean nullable,
      boolean virtual,
      String charset,
      String nationalCharset) {
    ColumnType type = null;
    String unsupported = null;
    switch (dataType) {
      case "CHAR", "VARCHAR2", "NCHAR", "NVARCHAR2", "CLOB", "NCLOB" -> {
        String set = dataType.startsWith("N") ? nationalCharset : charset;
        type =
            ColumnType.of("oracle", dataType, TypeFamily.TEXT, textSqlType(dataType))
                .withLob(dataType.endsWith("LOB"))
                .withFixedLength(dataType.endsWith("CHAR"))
                // an empty CLOB is not NULL, unlike an empty VARCHAR2
                .withEmptyIsNull(!dataType.endsWith("LOB"));
        if (UNICODE.contains(set)) {
          type = type.withCharacterSet(set, null);
        } else if (CHARSETS.containsKey(set)) {
          type = type.withCharacterSet(set, Charset.forName(CHARSETS.get(set)));
        } else {
          type = type.withCharacterSet(set, null);
          unsupported =
              "its character set "
                  + set
                  + " is not one ConciliumDb can check for characters it cannot store";
        }
      }
      case "NUMBER" -> {
        ColumnType number =
            ColumnType.of("oracle", dataType, TypeFamily.EXACT_NUMBER, Types.NUMERIC);
        // NUMBER keeps 38 significant digits when no precision is declared
        type = number.withNumber(precision == null ? 38 : precision, scale);
      }
      case "FLOAT" ->
          // a decimal NUMBER of 'precision' binary digits
          type =
              ColumnType.of("oracle", dataType, TypeFamily.EXACT_NUMBER, Types.NUMERIC)
                  .withNumber(
                      (int) Math.ceil((precision == null ? 126 : precision) * Math.log10(2)), null);
      case "BINARY_FLOAT" ->
          type =
              ColumnType.of("oracle", dataType, TypeFamily.FLOATING_POINT, BINARY_FLOAT)
                  .withSingle(true);
      case "BINARY_DOUBLE" ->
          type = ColumnType.of("oracle", dataType, TypeFamily.FLOATING_POINT, BINARY_DOUBLE);
      case "DATE" ->
          type =
              ColumnType.of("oracle", dataType, TypeFamily.DATE_TIME, Types.TIMESTAMP)
                  .withTemporal(0, false);
      case "RAW", "BLOB" ->
          type =
              ColumnType.of(
                      "oracle",
                      dataType,
                      TypeFamily.BINARY,
                      dataType.equals("RAW") ? Types.VARBINARY : Types.BLOB)
                  .withLob(dataType.equals("BLOB"))
                  // an empty BLOB is not NULL, unlike an empty RAW
                  .withEmptyIsNull(dataType.equals("RAW"));
      case "BOOLEAN" -> type = ColumnType.of("oracle", dataType, TypeFamily.BOOLEAN, Types.BOOLEAN);
      default -> {
        Matcher timestamp = TIMESTAMP.matcher(dataType);
        if (timestamp.matches()) {
          int fraction = Integer.parseInt(timestamp.group(1));
          type =
              (timestamp.group(2) == null
                      ? ColumnType.of("oracle", dataType, TypeFamily.DATE_TIME, Types.TIMESTAMP)
                      : ColumnType.of(
                          "oracle",
                          dataType,
                          TypeFamily.DATE_TIME_ZONE,
                          Types.TIMESTAMP_WITH_TIMEZONE))
                  .withTemporal(fraction, false);
        } else if (dataType.startsWith("INTERVAL ")) {
          type = ColumnType.of("oracle", dataType, TypeFamily.ENGINE_SPECIFIC, Types.VARCHAR);
        } else {
          type = ColumnType.of("oracle", dataType, TypeFamily.ENGINE_SPECIFIC, Types.OTHER);
          unsupported = "ConciliumDb does not read or write Oracle type " + dataType;
        }
      }
    }
    String keyUnsupported = unsupported != null ? unsupported : keyUnsupported(type, length);
    return new TableDescription.Column(name, type, nullable, virtual, unsupported, keyUnsupported);
  }

  private static int textSqlType(String dataType) {
    return switch (dataType) {
      case "CHAR" -> Types.CHAR;
      case "NCHAR" -> Types.NCHAR;
      case "NVARCHAR2" -> Types.NVARCHAR;
      case "CLOB" -> Types.CLOB;
      case "NCLOB" -> Types.NCLOB;
      default -> Types.VARCHAR;
    };
  }

  private static String keyUnsupported(ColumnType type, int length) {
    if (type.lob()) {
      return "a LOB cannot be a key column";
    }
    return switch (type.family()) {
      case EXACT_NUMBER, DATE_TIME, DATE_TIME_ZONE, BINARY -> null;
      case TEXT -> {
        if (!"AL32UTF8".equals(type.characterSet())) {
          yield "a text key needs a character set whose binary order is Unicode code point order"
              + " (AL32UTF8), and this column's is "
              + type.characterSet();
        }
        if (length > NLSSORT_LIMIT) {
          yield "a text key longer than " + NLSSORT_LIMIT + " bytes cannot be ordered by NLSSORT";
        }
        yield null;
      }
      default ->
          type.typeName()
              + " cannot be a key column (binary floating point, boolean, interval and object"
              + " types cannot)";
    };
  }

  /**
   * Text by its bytes in AL32UTF8, which is code point order; a {@code TIMESTAMP WITH [LOCAL] TIME
   * ZONE} by its instant; anything else by the column.
   */
  @Override
  public String keyOrderExpression(ColumnType type, String quotedColumn) {
    return switch (type.family()) {
      case TEXT -> "NLSSORT(" + quotedColumn + ", 'NLS_SORT=BINARY')";
      case DATE_TIME_ZONE -> "SYS_EXTRACT_UTC(" + quotedColumn + ")";
      default -> quotedColumn;
    };
  }

  /** {@code CHAR} keys compare blank-padded, as Oracle stores them. */
  @Override
  public Comparator<Object> keyComparator(ColumnType type) {
    return switch (type.family()) {
      case TEXT -> type.fixedLength() ? KeyOrder.BLANK_PADDED : KeyOrder.CODE_POINTS;
      case EXACT_NUMBER -> KeyOrder.NUMBERS;
      case BINARY -> KeyOrder.BYTES;
      default -> KeyOrder.NATURAL;
    };
  }

  /**
   * A time zone column is read as its UTC time, so neither the session's nor the JVM's time zone
   * plays a part; an interval as its {@code TO_CHAR} text.
   */
  @Override
  public String selectExpression(ColumnType type, String quotedColumn) {
    return switch (type.family()) {
      case DATE_TIME_ZONE -> "SYS_EXTRACT_UTC(" + quotedColumn + ")";
      case ENGINE_SPECIFIC -> "TO_CHAR(" + quotedColumn + ")";
      default -> quotedColumn;
    };
  }

  @Override
  public Object read(ResultSet rows, int index, ColumnType type) throws SQLException {
    if (type.family() == TypeFamily.DATE_TIME_ZONE) {
      LocalDateTime utc = rows.getObject(index, LocalDateTime.class);
      return utc == null ? null : utc.toInstant(ZoneOffset.UTC);
    }
    return DatabaseEngine.super.read(rows, index, type);
  }

  @Override
  public String placeholder(ColumnType type) {
    if (type.family() == TypeFamily.ENGINE_SPECIFIC) {
      return type.typeName().startsWith("INTERVAL YEAR") ? "TO_YMINTERVAL(?)" : "TO_DSINTERVAL(?)";
    }
    return "?";
  }

  /**
   * {@code BINARY_FLOAT} and {@code BINARY_DOUBLE} are bound as themselves: bound as a plain
   * number, the driver would send a {@code NUMBER}, which has no {@code NaN}. An empty LOB is bound
   * as an empty LOB locator: bound as an empty stream, Oracle would store {@code NULL}.
   */
  @Override
  public void bind(PreparedStatement statement, int index, Object value, ColumnType type)
      throws SQLException {
    if (type.lob() && isEmpty(value)) {
      Connection connection = statement.getConnection();
      switch (type.sqlType()) {
        case Types.CLOB -> statement.setClob(index, connection.createClob());
        case Types.NCLOB -> statement.setNClob(index, connection.createNClob());
        default -> statement.setBlob(index, connection.createBlob());
      }
      return;
    }
    if (type.family() == TypeFamily.FLOATING_POINT && value != null) {
      double number = (Double) value;
      statement.setObject(
          index, type.single() ? (Object) (float) number : (Object) number, type.sqlType());
      return;
    }
    DatabaseEngine.super.bind(statement, index, value, type);
  }

  private static boolean isEmpty(Object value) {
    if (value instanceof Lob lob) {
      return lob.length() == 0;
    }
    return value instanceof String text
        ? text.isEmpty()
        : value instanceof byte[] bytes && bytes.length == 0;
  }

  @Override
  public String locator() {
    return "ROWIDTOCHAR(ROWID)";
  }

  @Override
  public String locatorMatches() {
    return "ROWID = CHARTOROWID(?)";
  }

  /** Right after {@code SELECT}, the only place Oracle reads a hint. */
  @Override
  public String withHint(String select, String hint) {
    return "SELECT /*+ " + hint + " */ " + select.substring("SELECT ".length());
  }

  /**
   * Oracle has no read-only mode in JDBC: {@code SET TRANSACTION READ ONLY} gives the transaction
   * one snapshot.
   */
  @Override
  public void beginSnapshot(Connection connection) throws SQLException {
    connection.setAutoCommit(false);
    try (Statement statement = connection.createStatement()) {
      statement.execute("SET TRANSACTION READ ONLY");
    }
  }

  /**
   * {@code ORA-01466}: a read-only transaction cannot read a table altered in the seconds before it
   * began, such as by the pre hook.
   */
  @Override
  public boolean snapshotTooEarly(SQLException e) {
    return e.getErrorCode() == 1466;
  }

  /** {@code (SCHEMA.NAME)}, as the constraint errors name it in every message language. */
  private static final Pattern CONSTRAINT = Pattern.compile("\\(([^()\\s'\"]+\\.[^()\\s'\"]+)\\)");

  /** {@code ("SCHEMA"."TABLE"."COLUMN")}, of a null rejected by a column. */
  private static final Pattern NULL_COLUMN =
      Pattern.compile("\\((\"[^\"]+\"\\.\"[^\"]+\"\\.\"[^\"]+\")\\)");

  /**
   * The names are taken by error code and only from the first line: messages are translated, and
   * later lines may quote row values ({@code ORA-03301}).
   */
  @Override
  public Optional<String> errorSubject(SQLException e) {
    String message = e.getMessage() == null ? "" : e.getMessage().lines().findFirst().orElse("");
    return switch (e.getErrorCode()) {
      case 1, 2290, 2291, 2292 -> found(CONSTRAINT, message).map(name -> "constraint " + name);
      case 1400, 1407 -> found(NULL_COLUMN, message).map(name -> "column " + name);
      default -> Optional.empty();
    };
  }

  private static Optional<String> found(Pattern pattern, String message) {
    Matcher matcher = pattern.matcher(message);
    return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
  }

  /** Parse errors ({@code ORA-009xx}), missing privileges and PL/SQL compilation errors. */
  @Override
  public boolean errorMessageIsSafe(SQLException e) {
    int code = e.getErrorCode();
    return (code >= 900 && code <= 999) || code == 1031 || code == 6550;
  }

  /** {@code DATE} holds a time of day, so it is read as a {@link LocalDateTime}. */
  @Override
  public Object hookValue(ResultSet rows, int column) throws SQLException {
    if (isDate(rows.getMetaData().getColumnTypeName(column))) {
      return rows.getObject(column, LocalDateTime.class);
    }
    return DatabaseEngine.super.hookValue(rows, column);
  }

  /**
   * An alternative-quoted literal {@code q'X...X'} or {@code nq'X...X'} (not the end of a longer
   * name), closed by {@code X}, or its pair for {@code [ { < (}, followed by a quote.
   */
  @Override
  public int quotedSectionEnd(String sql, int start) {
    if (start > 0 && isNamePart(sql.charAt(start - 1))) {
      return -1;
    }
    int q = start;
    if (Character.toLowerCase(sql.charAt(q)) == 'n') {
      q++;
    }
    if (q + 2 >= sql.length()
        || Character.toLowerCase(sql.charAt(q)) != 'q'
        || sql.charAt(q + 1) != '\'') {
      return -1;
    }
    char open = sql.charAt(q + 2);
    char close =
        switch (open) {
          case '[' -> ']';
          case '{' -> '}';
          case '<' -> '>';
          case '(' -> ')';
          default -> open;
        };
    int end = sql.indexOf(close + "'", q + 3);
    return end < 0 ? UNTERMINATED : end + 2;
  }

  private static boolean isNamePart(char c) {
    return Character.isLetterOrDigit(c) || c == '_' || c == '$' || c == '#';
  }

  /**
   * {@code BINARY_DOUBLE} and {@code BINARY_FLOAT} are bound as themselves, {@code NULL} included:
   * bound untyped, the driver would send a {@code NUMBER}, which has no {@code NaN}.
   */
  @Override
  public void bindHookValue(
      PreparedStatement statement, int index, Object value, int jdbcType, String typeName)
      throws SQLException {
    String name = typeName == null ? "" : typeName.toUpperCase(Locale.ROOT);
    Integer bindType =
        switch (name) {
          case "BINARY_DOUBLE" -> BINARY_DOUBLE;
          case "BINARY_FLOAT" -> BINARY_FLOAT;
          default -> null;
        };
    if (bindType == null) {
      DatabaseEngine.super.bindHookValue(statement, index, value, jdbcType, typeName);
    } else if (value == null) {
      statement.setNull(index, bindType);
    } else {
      statement.setObject(index, value, bindType);
    }
  }

  /**
   * The standard literals, except {@code DATE}, written with {@code TO_DATE} and an explicit format
   * because the ANSI {@code DATE '...'} literal drops the time of day, {@code FLOAT}, an exact
   * number whatever JDBC type the driver reports, and {@code BOOLEAN}, which is not supported.
   */
  @Override
  public Optional<String> literal(Object value, int jdbcType, String typeName) {
    if (isDate(typeName)) {
      return value instanceof LocalDateTime date
          ? Optional.of("TO_DATE('" + SqlLiterals.dateTime(date) + "', 'YYYY-MM-DD HH24:MI:SS')")
          : Optional.empty();
    }
    if (jdbcType == Types.BOOLEAN || jdbcType == Types.BIT) {
      return Optional.empty();
    }
    if (typeName != null
        && typeName.equalsIgnoreCase("FLOAT")
        && value instanceof BigDecimal decimal) {
      return Optional.of(decimal.toPlainString());
    }
    return SqlLiterals.standard(value, jdbcType);
  }

  private static boolean isDate(String typeName) {
    return typeName != null && typeName.equalsIgnoreCase("DATE");
  }

  private static String currentSchema(Connection connection) throws SQLException {
    try (Statement statement = connection.createStatement();
        ResultSet rows =
            statement.executeQuery("SELECT SYS_CONTEXT('USERENV', 'CURRENT_SCHEMA') FROM DUAL")) {
      rows.next();
      return rows.getString(1);
    }
  }

  private static Map<String, String> characterSets(Connection connection) throws SQLException {
    Map<String, String> sets = new HashMap<>();
    try (Statement statement = connection.createStatement();
        ResultSet rows =
            statement.executeQuery(
                "SELECT PARAMETER, VALUE FROM NLS_DATABASE_PARAMETERS WHERE PARAMETER IN"
                    + " ('NLS_CHARACTERSET', 'NLS_NCHAR_CHARACTERSET')")) {
      while (rows.next()) {
        sets.put(rows.getString(1), rows.getString(2));
      }
    }
    return sets;
  }

  /**
   * Foreign keys whose constraint is {@code ENABLED} ({@code VALIDATE} or {@code NOVALIDATE}: both
   * check every delete), from any schema whose constraints the user can see.
   */
  @Override
  public List<Reference> enforcedReferences(Connection connection, StoredTable table)
      throws SQLException {
    String sql =
        "SELECT c.OWNER, c.TABLE_NAME, c.CONSTRAINT_NAME, c.DELETE_RULE, cc.COLUMN_NAME,"
            + " pc.COLUMN_NAME"
            + " FROM ALL_CONSTRAINTS p"
            + " JOIN ALL_CONSTRAINTS c ON c.R_OWNER = p.OWNER"
            + " AND c.R_CONSTRAINT_NAME = p.CONSTRAINT_NAME"
            + " JOIN ALL_CONS_COLUMNS cc ON cc.OWNER = c.OWNER"
            + " AND cc.CONSTRAINT_NAME = c.CONSTRAINT_NAME"
            + " JOIN ALL_CONS_COLUMNS pc ON pc.OWNER = p.OWNER"
            + " AND pc.CONSTRAINT_NAME = p.CONSTRAINT_NAME AND pc.POSITION = cc.POSITION"
            + " WHERE p.OWNER = ? AND p.TABLE_NAME = ? AND p.CONSTRAINT_TYPE IN ('P', 'U')"
            + " AND c.CONSTRAINT_TYPE = 'R' AND c.STATUS = 'ENABLED'"
            + " ORDER BY c.OWNER, c.CONSTRAINT_NAME, cc.POSITION";
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setString(1, table.schema());
      statement.setString(2, table.name());
      try (ResultSet rs = statement.executeQuery()) {
        return References.read(rs, "CASCADE");
      }
    }
  }
}
