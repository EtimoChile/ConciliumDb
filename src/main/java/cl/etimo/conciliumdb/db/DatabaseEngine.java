package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.Lob;
import cl.etimo.conciliumdb.core.ValueException;
import java.io.ByteArrayInputStream;
import java.io.StringReader;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/**
 * Engine contract (README.md > "Runtime and database support"): what ConciliumDb needs from each
 * engine to read both sides in the canonical key order, compare values as the target stores them
 * and write the target by row locator. A thin profile per engine; everything else is
 * engine-independent.
 */
public interface DatabaseEngine {

  /** Engine name as written in environment files ({@code oracle}, {@code postgresql}). */
  String name();

  /**
   * Describes table {@code table} of {@code schema} (the session's current schema when {@code
   * null}) from the data dictionary: its columns, what each stores and whether it can be a key, and
   * its primary key. Names are used exactly as written. Empty when the table does not exist.
   */
  Optional<TableDescription> describe(Connection connection, String schema, String table)
      throws SQLException;

  /**
   * The foreign keys referencing {@code table} that the database enforces, on this connection and
   * in its current state, when rows of the table are deleted (InitiumDb DEC-029). A disabled
   * constraint, or one whose triggers do not fire in this session, is left out.
   */
  List<Reference> enforcedReferences(Connection connection, StoredTable table) throws SQLException;

  /** Table, in the schema of the connected user, whose row releases the automatic protection. */
  String UNPROTECTION_TABLE = "CDB_UNPROTECTED";

  /**
   * The schema that holds {@link #UNPROTECTION_TABLE}: the one of the connected user, never a
   * search path that could reach another user's table (DEC-031). Defaults to the session's schema.
   */
  default String markerSchema(Connection connection) throws SQLException {
    return connection.getSchema();
  }

  /**
   * The environment name held by the single row of {@link #UNPROTECTION_TABLE} in {@link
   * #markerSchema}, read with standard SQL (DEC-031). Empty when the table does not exist, the user
   * cannot see it, it cannot be read, or it does not hold exactly one row: in every such case the
   * database stays protected. Never writes.
   */
  default Optional<String> unprotectionMarker(Connection connection) {
    try {
      String schema = markerSchema(connection);
      if (schema == null) {
        return Optional.empty();
      }
      try (Statement statement = connection.createStatement();
          ResultSet rows =
              statement.executeQuery(
                  "SELECT ENVIRONMENT FROM "
                      + ReadQuery.quote(schema)
                      + "."
                      + UNPROTECTION_TABLE)) {
        if (!rows.next()) {
          return Optional.empty();
        }
        String environment = rows.getString(1);
        return rows.next() ? Optional.empty() : Optional.ofNullable(environment);
      }
    } catch (SQLException e) {
      return Optional.empty();
    }
  }

  /**
   * The {@code ORDER BY} expression of a key column, {@code quotedColumn} being its quoted name,
   * that sorts as {@link #keyComparator} compares (DEC-006); {@code NULLS FIRST} is added by the
   * caller. Only for columns whose {@link TableDescription.Column#keyUnsupported} is {@code null}.
   */
  String keyOrderExpression(ColumnType type, String quotedColumn);

  /**
   * The comparator of two non-null canonical values of a key column of this type, the order {@link
   * #keyOrderExpression} produces. The merge compares keys with the target's comparators.
   */
  Comparator<Object> keyComparator(ColumnType type);

  /** The select-list expression that reads a column. Defaults to the quoted column. */
  default String selectExpression(ColumnType type, String quotedColumn) {
    return quotedColumn;
  }

  /**
   * Reads column {@code index} of the current row, selected by {@link #selectExpression}, as a
   * canonical value of its family (see {@link cl.etimo.conciliumdb.core.TypeFamily}), or {@code
   * null}. Dates and timestamps are read free of the JVM's time zone. Defaults to standard JDBC.
   *
   * @throws ValueException when the value has no canonical form
   */
  default Object read(ResultSet rows, int index, ColumnType type) throws SQLException {
    return switch (type.family()) {
      case TEXT -> type.lob() ? JdbcLob.of(rows.getClob(index)) : rows.getString(index);
      case ENGINE_SPECIFIC -> rows.getString(index);
      case EXACT_NUMBER -> rows.getBigDecimal(index);
      case FLOATING_POINT -> {
        double value = type.single() ? rows.getFloat(index) : rows.getDouble(index);
        yield rows.wasNull() ? null : value;
      }
      case DATE_TIME ->
          type.dateOnly()
              ? Optional.ofNullable(rows.getObject(index, LocalDate.class))
                  .map(LocalDate::atStartOfDay)
                  .orElse(null)
              : rows.getObject(index, LocalDateTime.class);
      case DATE_TIME_ZONE ->
          Optional.ofNullable(rows.getObject(index, OffsetDateTime.class))
              .map(OffsetDateTime::toInstant)
              .orElse(null);
      case BINARY -> type.lob() ? JdbcLob.of(rows.getBlob(index)) : rows.getBytes(index);
      case BOOLEAN -> {
        boolean value = rows.getBoolean(index);
        yield rows.wasNull() ? null : value;
      }
    };
  }

  /** The placeholder that writes a column ({@code CAST(? AS ...)} and the like). Defaults to ?. */
  default String placeholder(ColumnType type) {
    return "?";
  }

  /**
   * Binds the canonical value {@code value} (as {@link cl.etimo.conciliumdb.core.Values#toTarget}
   * gives it, {@code null} included) to the placeholder of a column of type {@code type}. Defaults
   * to standard JDBC.
   */
  default void bind(PreparedStatement statement, int index, Object value, ColumnType type)
      throws SQLException {
    if (value == null) {
      statement.setNull(index, type.sqlType());
      return;
    }
    if (value instanceof Lob lob) {
      if (lob.binary()) {
        statement.setBinaryStream(index, lob.bytes(), lob.length());
      } else if (type.sqlType() == Types.NCLOB) {
        statement.setNCharacterStream(index, lob.characters(), lob.length());
      } else {
        statement.setCharacterStream(index, lob.characters(), lob.length());
      }
      return;
    }
    switch (type.family()) {
      case TEXT -> {
        String text = (String) value;
        // national types (Oracle NCHAR, NVARCHAR2, NCLOB) bind as such, so the value is not
        // converted through the database character set first
        boolean national =
            switch (type.sqlType()) {
              case Types.NCHAR, Types.NVARCHAR, Types.LONGNVARCHAR, Types.NCLOB -> true;
              default -> false;
            };
        if (type.lob()) {
          StringReader reader = new StringReader(text);
          if (national) {
            statement.setNCharacterStream(index, reader, text.length());
          } else {
            statement.setCharacterStream(index, reader, text.length());
          }
        } else if (national) {
          statement.setNString(index, text);
        } else {
          statement.setString(index, text);
        }
      }
      case ENGINE_SPECIFIC -> statement.setString(index, (String) value);
      case EXACT_NUMBER -> statement.setBigDecimal(index, (BigDecimal) value);
      case FLOATING_POINT -> {
        double number = (Double) value;
        if (type.single()) {
          statement.setFloat(index, (float) number);
        } else {
          statement.setDouble(index, number);
        }
      }
      case DATE_TIME -> {
        LocalDateTime time = (LocalDateTime) value;
        statement.setObject(index, type.dateOnly() ? time.toLocalDate() : time);
      }
      case DATE_TIME_ZONE -> statement.setObject(index, ((Instant) value).atOffset(ZoneOffset.UTC));
      case BINARY -> {
        byte[] bytes = (byte[]) value;
        if (type.lob()) {
          statement.setBinaryStream(index, new ByteArrayInputStream(bytes), bytes.length);
        } else {
          statement.setBytes(index, bytes);
        }
      }
      case BOOLEAN -> statement.setBoolean(index, (Boolean) value);
    }
  }

  /** Select-list expression that reads a target row's locator as text (Oracle {@code ROWID}). */
  String locator();

  /**
   * Condition that matches the row whose locator, as {@link #locator} read it, is bound by {@link
   * #bindLocator}.
   */
  String locatorMatches();

  /**
   * Binds a locator to the placeholders of {@link #locatorMatches} starting at {@code index} and
   * returns the index after them. By default the condition has one placeholder for the whole text.
   */
  default int bindLocator(PreparedStatement statement, int index, String locator)
      throws SQLException {
    statement.setString(index, locator);
    return index + 1;
  }

  /**
   * Places the optimizer hint {@code hint} (written without {@code /*+ * /}) in the read statement
   * {@code select}, which starts with {@code SELECT } (DEC-017).
   */
  String withHint(String select, String hint);

  /**
   * The condition that matches a key column holding the value bound to its placeholder, as the
   * target read it (DEC-008). Defaults to equality with {@link #placeholder}.
   */
  default String keyMatches(ColumnType type, String quotedColumn) {
    return quotedColumn + " = " + placeholder(type);
  }

  /**
   * Whether an insert can give a value to a {@code GENERATED ALWAYS} identity column, with {@link
   * #insertClause}. Defaults to false.
   */
  default boolean writesAlwaysIdentity() {
    return false;
  }

  /**
   * What goes between the column list and {@code VALUES} of an insert of {@code columns} ({@code
   * OVERRIDING SYSTEM VALUE}). Defaults to nothing.
   */
  default String insertClause(List<TableDescription.Column> columns) {
    return "";
  }

  /**
   * Starts on {@code connection} the read-only transaction that gives every table of a transfer one
   * snapshot (DEC-008). Defaults to {@code REPEATABLE READ}, read-only.
   */
  default void beginSnapshot(Connection connection) throws SQLException {
    connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
    connection.setReadOnly(true);
    connection.setAutoCommit(false);
  }

  /**
   * Whether {@code e} means that a snapshot cannot read a table because its definition changed
   * moments before the snapshot began, so that a later snapshot can.
   */
  default boolean snapshotTooEarly(SQLException e) {
    return false;
  }

  /**
   * The names of the constraint or column that the error is about, or empty. Only names are
   * returned, never the driver's message, which may quote row values.
   */
  default Optional<String> errorSubject(SQLException e) {
    return Optional.empty();
  }

  /**
   * Whether the driver's message for this error speaks of the statement and its objects only, so it
   * can be shown without revealing row values. Defaults to false.
   */
  default boolean errorMessageIsSafe(SQLException e) {
    return false;
  }

  /**
   * A fixed description of the error taken from its codes only, for errors whose message is not
   * shown, or empty. It never holds any text of the driver's message.
   */
  default Optional<String> errorCondition(SQLException e) {
    return Optional.empty();
  }

  /**
   * Reads column {@code column} of the current row for a hook variable (DEC-009, InitiumDb
   * DEC-020). Dates, times and timestamps without time zone are read free of the JVM's time zone;
   * anything else as the driver's own object.
   */
  default Object hookValue(ResultSet rows, int column) throws SQLException {
    return switch (rows.getMetaData().getColumnType(column)) {
      case Types.DATE -> rows.getObject(column, LocalDate.class);
      // java.sql.Time keeps only milliseconds
      case Types.TIME -> rows.getObject(column, LocalTime.class);
      case Types.TIMESTAMP -> rows.getObject(column, LocalDateTime.class);
      default -> rows.getObject(column);
    };
  }

  /**
   * Writes a non-null hook variable as an SQL literal of this engine, or empty when its type has no
   * supported literal. Defaults to {@link SqlLiterals#standard}.
   */
  default Optional<String> literal(Object value, int jdbcType, String typeName) {
    return SqlLiterals.standard(value, jdbcType);
  }

  /** What {@link #quotedSectionEnd} returns for a section that is never closed. */
  int UNTERMINATED = Integer.MAX_VALUE;

  /**
   * Whether the quoted section starting at {@code start} is one that holds procedure bodies, which
   * hooks do not take. Defaults to false.
   */
  default boolean procedureBody(String sql, int start) {
    return false;
  }

  /**
   * The index after an engine-specific quoted section starting at {@code start} of a hook
   * statement, {@link #UNTERMINATED}, or {@code -1} when none starts there; variable references
   * inside it are left as written. Standard {@code '...'} and {@code "..."} are handled by the
   * caller.
   */
  default int quotedSectionEnd(String sql, int start) {
    return -1;
  }

  /** Binds a hook variable, {@code null} included, with the type of the column it came from. */
  default void bindHookValue(
      PreparedStatement statement, int index, Object value, int jdbcType, String typeName)
      throws SQLException {
    if (value == null) {
      statement.setNull(index, jdbcType);
    } else {
      statement.setObject(index, value);
    }
  }
}
