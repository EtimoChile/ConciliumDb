package cl.etimo.conciliumdb.adapters.oracle;

import static cl.etimo.conciliumdb.Columns.ora;
import static cl.etimo.conciliumdb.Columns.oracle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.db.Engines;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import java.io.Reader;
import java.math.BigDecimal;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.NClob;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Contract: README.md > "Runtime and database support" (the Oracle profile, DEC-006/007/017). */
class OracleEngineTest {

  private final OracleEngine engine = new OracleEngine();

  /** A connection whose dictionary holds table APP.T: ID NUMBER(10) primary key, NAME VARCHAR2. */
  private static Connection dictionary(boolean tableExists) throws SQLException {
    Connection connection = mock(Connection.class);
    Statement statement = mock(Statement.class);
    when(connection.createStatement()).thenReturn(statement);
    ResultSet charsets = mock(ResultSet.class);
    when(statement.executeQuery(contains("NLS_DATABASE_PARAMETERS"))).thenReturn(charsets);
    when(charsets.next()).thenReturn(true, true, false);
    when(charsets.getString(1)).thenReturn("NLS_CHARACTERSET", "NLS_NCHAR_CHARACTERSET");
    when(charsets.getString(2)).thenReturn("AL32UTF8", "AL16UTF16");
    ResultSet schema = mock(ResultSet.class);
    when(statement.executeQuery(contains("CURRENT_SCHEMA"))).thenReturn(schema);
    when(schema.getString(1)).thenReturn("APP");

    PreparedStatement describe = mock(PreparedStatement.class);
    when(connection.prepareStatement(contains("ALL_TAB_COLS"))).thenReturn(describe);
    ResultSet columns = mock(ResultSet.class);
    when(describe.executeQuery()).thenReturn(columns);
    if (tableExists) {
      when(columns.next()).thenReturn(true, true, false);
    } else {
      when(columns.next()).thenReturn(false);
    }
    when(columns.getString("COLUMN_NAME")).thenReturn("ID", "NAME");
    when(columns.getString("DATA_TYPE")).thenReturn("NUMBER", "VARCHAR2");
    when(columns.getInt("DATA_LENGTH")).thenReturn(22, 50);
    when(columns.getInt("DATA_PRECISION")).thenReturn(10, 0);
    when(columns.getInt("DATA_SCALE")).thenReturn(0, 0);
    when(columns.wasNull()).thenReturn(false, false, true, true);
    when(columns.getString("NULLABLE")).thenReturn("N", "Y");
    when(columns.getString("VIRTUAL_COLUMN")).thenReturn("NO", "NO");

    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    when(connection.getMetaData()).thenReturn(metaData);
    ResultSet primaryKey = mock(ResultSet.class);
    when(metaData.getPrimaryKeys(any(), any(), any())).thenReturn(primaryKey);
    when(primaryKey.next()).thenReturn(true, false);
    when(primaryKey.getInt("KEY_SEQ")).thenReturn(1);
    when(primaryKey.getString("COLUMN_NAME")).thenReturn("ID");
    return connection;
  }

  @Test
  void engineNameOracleSelectsThisProfile() {
    // Spec: README.md > Environment files (engine: oracle)
    // Given / When / Then
    assertThat(Engines.engine("oracle")).isInstanceOf(OracleEngine.class);
    assertThat(engine.name()).isEqualTo("oracle");
  }

  @Test
  void describesATableFromTheDataDictionaryInTheCurrentSchema() throws SQLException {
    // Spec: README.md > Validation (tables, columns and keys are read from the dictionary)
    // Given
    Connection connection = dictionary(true);
    // When
    TableDescription table = engine.describe(connection, null, "T").orElseThrow();
    // Then
    assertThat(table.schema()).isEqualTo("APP");
    assertThat(table.primaryKey()).containsExactly("ID");
    TableDescription.Column id = table.column("ID").orElseThrow();
    assertThat(id.nullable()).isFalse();
    assertThat(id.type().family()).isEqualTo(TypeFamily.EXACT_NUMBER);
    assertThat(id.type().digits()).isEqualTo(10);
    assertThat(id.type().scale()).isZero();
    TableDescription.Column name = table.column("NAME").orElseThrow();
    assertThat(name.nullable()).isTrue();
    assertThat(name.type().emptyIsNull()).isTrue();
    assertThat(name.keyUnsupported()).isNull();
    verify(connection.getMetaData()).getPrimaryKeys(null, "APP", "T");
  }

  @Test
  void aTableTheDictionaryDoesNotHoldIsNotDescribed() throws SQLException {
    // Spec: README.md > Validation (a missing table fails validation)
    // Given / When
    Optional<TableDescription> table = engine.describe(dictionary(false), "APP", "MISSING");
    // Then
    assertThat(table).isEmpty();
  }

  @Test
  void eachDictionaryTypeMapsToItsCanonicalFamily() {
    // Spec: README.md > Comparing values (types by family)
    // Given / When / Then
    assertThat(ora("CHAR").fixedLength()).isTrue();
    assertThat(ora("CLOB").lob()).isTrue();
    assertThat(ora("NCLOB").lob()).isTrue();
    assertThat(ora("BLOB").lob()).isTrue();
    assertThat(ora("NUMBER").digits()).isEqualTo(38);
    assertThat(ora("NUMBER").scale()).isNull();
    assertThat(ora("FLOAT", 126, null).digits()).isEqualTo(38);
    assertThat(ora("FLOAT", 63, null).family()).isEqualTo(TypeFamily.EXACT_NUMBER);
    assertThat(ora("BINARY_FLOAT").single()).isTrue();
    assertThat(ora("BINARY_DOUBLE").family()).isEqualTo(TypeFamily.FLOATING_POINT);
    assertThat(ora("DATE").fractionDigits()).isZero();
    assertThat(ora("DATE").dateOnly()).isFalse();
    assertThat(ora("TIMESTAMP(3)").fractionDigits()).isEqualTo(3);
    assertThat(ora("TIMESTAMP(6) WITH TIME ZONE").family()).isEqualTo(TypeFamily.DATE_TIME_ZONE);
    assertThat(ora("TIMESTAMP(9) WITH LOCAL TIME ZONE").family())
        .isEqualTo(TypeFamily.DATE_TIME_ZONE);
    assertThat(ora("RAW").emptyIsNull()).isTrue();
    assertThat(ora("BOOLEAN").family()).isEqualTo(TypeFamily.BOOLEAN);
    assertThat(ora("INTERVAL YEAR(2) TO MONTH").family()).isEqualTo(TypeFamily.ENGINE_SPECIFIC);
  }

  @Test
  void aTypeConciliumDbCannotReadOrWriteMarksTheColumnUnsupported() {
    // Spec: README.md > Validation (unsupported column types)
    // Given / When
    TableDescription.Column xml = oracle("XMLTYPE", 2000, null, null);
    TableDescription.Column geometry = oracle("SDO_GEOMETRY", 1, null, null);
    // Then
    assertThat(xml.unsupported()).contains("XMLTYPE");
    assertThat(geometry.unsupported()).contains("SDO_GEOMETRY");
    assertThat(oracle("INTERVAL DAY(2) TO SECOND(6)", 11, null, null).unsupported()).isNull();
  }

  @Test
  void theReadOrdersTextByBinaryNlssortAndTimeZonesByUtc() {
    // Spec: README.md > Key order (Oracle: NLSSORT binary, SYS_EXTRACT_UTC), DEC-006
    // Given
    TableDescription.Column name = oracle("VARCHAR2", 50, null, null);
    TableDescription.Column at =
        new TableDescription.Column(
            "AT", ora("TIMESTAMP(6) WITH TIME ZONE"), false, false, null, null);
    TableDescription.Column id =
        new TableDescription.Column("ID", ora("NUMBER", 10, 0), false, false, null, null);
    // When
    String sql =
        ReadQuery.sql(
            engine, "APP", "T", List.of(id, name, at), List.of(name, at, id), null, null, true);
    // Then
    assertThat(sql)
        .isEqualTo(
            "SELECT \"ID\", \"C\", SYS_EXTRACT_UTC(\"AT\"), ROWIDTOCHAR(ROWID) FROM \"APP\".\"T\""
                + " ORDER BY NLSSORT(\"C\", 'NLS_SORT=BINARY') NULLS FIRST,"
                + " SYS_EXTRACT_UTC(\"AT\") NULLS FIRST, \"ID\" NULLS FIRST");
  }

  @Test
  void theHintGoesRightAfterSelectAndTheConditionStaysEnclosed() {
    // Spec: README.md > Tables (hint, where), DEC-017
    // Given
    TableDescription.Column id =
        new TableDescription.Column("ID", ora("NUMBER", 10, 0), false, false, null, null);
    // When
    String sql =
        ReadQuery.sql(
            engine,
            null,
            "T",
            List.of(id),
            List.of(id),
            "STATUS = 'A' -- active",
            "INDEX(T T_PK)",
            false);
    // Then
    assertThat(sql)
        .isEqualTo(
            "SELECT /*+ INDEX(T T_PK) */ \"ID\" FROM \"T\" WHERE (STATUS = 'A' -- active\n)"
                + " ORDER BY \"ID\" NULLS FIRST");
  }

  @Test
  void aHintThatWouldCloseItsCommentFails() {
    // Spec: README.md > Validation (hint without delimiters)
    // Given
    TableDescription.Column id =
        new TableDescription.Column("ID", ora("NUMBER", 10, 0), false, false, null, null);
    // When / Then
    assertThatThrownBy(
            () ->
                ReadQuery.sql(
                    engine, null, "T", List.of(id), List.of(id), null, "FULL(T) */ x", false))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("'T'");
    assertThatThrownBy(() -> ReadQuery.requireHint("/*+ FULL(T) */", "targetHint", "T"))
        .hasMessageContaining("targetHint");
  }

  @Test
  void namesAreQuotedExactlyAsWritten() {
    // Spec: README.md > Tables (names as written, DEC-012)
    // Given / When / Then
    assertThat(ReadQuery.quote("Mixed\"Case")).isEqualTo("\"Mixed\"\"Case\"");
  }

  @Test
  void aTimestampWithTimeZoneIsReadAsItsUtcInstant() throws SQLException {
    // Spec: README.md > Comparing values (timestamps with time zone as instants)
    // Given
    ResultSet rows = mock(ResultSet.class);
    when(rows.getObject(1, LocalDateTime.class)).thenReturn(LocalDateTime.of(2026, 6, 1, 12, 0));
    when(rows.getObject(2, LocalDateTime.class)).thenReturn(null);
    ColumnType type = ora("TIMESTAMP(6) WITH TIME ZONE");
    // When / Then
    assertThat(engine.read(rows, 1, type)).isEqualTo(Instant.parse("2026-06-01T12:00:00Z"));
    assertThat(engine.read(rows, 2, type)).isNull();
  }

  @Test
  void aNullBinaryFloatIsReadAsNullNotZero() throws SQLException {
    // Spec: README.md > Comparing values (NULL equals only NULL)
    // Given
    ResultSet rows = mock(ResultSet.class);
    when(rows.getDouble(1)).thenReturn(0.0d);
    when(rows.wasNull()).thenReturn(true);
    // When / Then
    assertThat(engine.read(rows, 1, ora("BINARY_DOUBLE"))).isNull();
  }

  @Test
  void binaryFloatingPointIsBoundAsItselfSoNanSurvives() throws SQLException {
    // Spec: README.md > Comparing values (binary floating point bit for bit)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    engine.bind(statement, 1, Double.NaN, ora("BINARY_DOUBLE"));
    engine.bind(statement, 2, 0.5d, ora("BINARY_FLOAT"));
    engine.bind(statement, 3, null, ora("BINARY_FLOAT"));
    // Then
    verify(statement).setObject(1, Double.NaN, 101);
    verify(statement).setObject(2, 0.5f, 100);
    verify(statement).setNull(3, 100);
  }

  @Test
  void lobsAndNumbersAreBoundThroughStandardJdbc() throws SQLException {
    // Spec: README.md > Comparing values (LOBs)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    engine.bind(statement, 1, "text", ora("CLOB"));
    engine.bind(statement, 2, new BigDecimal("1.5"), ora("NUMBER"));
    engine.bind(statement, 3, LocalDateTime.of(2026, 1, 1, 0, 0), ora("DATE"));
    // Then
    verify(statement).setCharacterStream(eq(1), any(Reader.class), eq(4));
    verify(statement).setBigDecimal(2, new BigDecimal("1.5"));
    verify(statement).setObject(3, LocalDateTime.of(2026, 1, 1, 0, 0));
  }

  @Test
  void anEmptyLobIsBoundAsAnEmptyLobLocatorNotAsNull() throws SQLException {
    // Spec: README.md > Comparing values (an empty Oracle LOB is not NULL)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    Connection connection = mock(Connection.class);
    when(statement.getConnection()).thenReturn(connection);
    Clob clob = mock(Clob.class);
    NClob nclob = mock(NClob.class);
    Blob blob = mock(Blob.class);
    when(connection.createClob()).thenReturn(clob);
    when(connection.createNClob()).thenReturn(nclob);
    when(connection.createBlob()).thenReturn(blob);
    // When
    engine.bind(statement, 1, "", ora("CLOB"));
    engine.bind(statement, 2, "", ora("NCLOB"));
    engine.bind(statement, 3, new byte[0], ora("BLOB"));
    engine.bind(statement, 4, null, ora("BLOB"));
    // Then
    verify(statement).setClob(1, clob);
    verify(statement).setNClob(2, nclob);
    verify(statement).setBlob(3, blob);
    verify(statement).setNull(4, Types.BLOB);
  }

  @Test
  void nationalCharacterColumnsAreBoundWithNationalCharacterSetters() throws SQLException {
    // Spec: README.md > Type conversions (NCHAR, NVARCHAR2 and NCLOB keep the national repertoire)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    engine.bind(statement, 1, "ñ€", ora("NVARCHAR2"));
    engine.bind(statement, 2, "ñ€", ora("NCHAR"));
    engine.bind(statement, 3, "ñ€", ora("NCLOB"));
    engine.bind(statement, 4, "ñ€", ora("VARCHAR2"));
    engine.bind(statement, 5, "ñ€", ora("CLOB"));
    // Then
    verify(statement).setNString(1, "ñ€");
    verify(statement).setNString(2, "ñ€");
    verify(statement).setNCharacterStream(eq(3), any(Reader.class), eq(2L));
    verify(statement).setString(4, "ñ€");
    verify(statement).setCharacterStream(eq(5), any(Reader.class), eq(2));
  }

  @Test
  void intervalsAreReadAndWrittenAsTheirText() {
    // Spec: README.md > Type conversions (engine-specific types within one engine)
    // Given
    ColumnType yearMonth = ora("INTERVAL YEAR(2) TO MONTH");
    ColumnType daySecond = ora("INTERVAL DAY(2) TO SECOND(6)");
    // When / Then
    assertThat(engine.selectExpression(daySecond, "\"D\"")).isEqualTo("TO_CHAR(\"D\")");
    assertThat(engine.placeholder(yearMonth)).isEqualTo("TO_YMINTERVAL(?)");
    assertThat(engine.placeholder(daySecond)).isEqualTo("TO_DSINTERVAL(?)");
    assertThat(engine.placeholder(ora("NUMBER"))).isEqualTo("?");
  }

  @Test
  void theRowLocatorIsTheRowidAsText() throws SQLException {
    // Spec: README.md > How the merge works (target rows by locator)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    int next = engine.bindLocator(statement, 3, "AAAR3sAAEAAAACXAAA");
    // Then
    assertThat(engine.locator()).isEqualTo("ROWIDTOCHAR(ROWID)");
    assertThat(engine.locatorMatches()).isEqualTo("ROWID = CHARTOROWID(?)");
    assertThat(next).isEqualTo(4);
    verify(statement).setString(3, "AAAR3sAAEAAAACXAAA");
  }

  @Test
  void numbersAreReadThroughStandardJdbc() throws SQLException {
    // Spec: README.md > Comparing values (numbers by value)
    // Given
    ResultSet rows = mock(ResultSet.class);
    when(rows.getBigDecimal(anyInt())).thenReturn(new BigDecimal("1.50"));
    when(rows.getString(anyString())).thenReturn(null);
    // When / Then
    assertThat(engine.read(rows, 1, ora("NUMBER"))).isEqualTo(new BigDecimal("1.50"));
  }

  @Test
  void errorsAreNamedInAnyMessageLanguageWithoutRowValues() {
    // Spec: README.md > Errors, repeatability and observability
    // Given messages as Oracle 23 writes them, the second line quoting a value
    SQLException unique =
        new SQLException(
            "ORA-00001: Se ha violado la restriccion unica (HR.ONE_V) para la tabla HR.T\n"
                + "ORA-03301: ya existe la fila con los valores de columna (V:'Zulema.x')",
            "23000",
            1);
    SQLException nulls =
        new SQLException("ORA-01400: cannot insert NULL into (\"HR\".\"T\".\"V\")", "23000", 1400);
    SQLException other = new SQLException("ORA-01722: invalid number (a.b)", "42000", 1722);
    // When / Then
    assertThat(engine.errorSubject(unique)).contains("constraint HR.ONE_V");
    assertThat(engine.errorSubject(nulls)).contains("column \"HR\".\"T\".\"V\"");
    assertThat(engine.errorSubject(other)).isEmpty();
  }

  @Test
  void unprotectionMarkerIsTheEnvironmentNamedByTheSingleRowOfTheTable() throws SQLException {
    // Spec: README.md > Protected environments (unprotection marker), DEC-031
    // Given
    Connection connection = mock(Connection.class);
    when(connection.getSchema()).thenReturn("SYNC_USER");
    Statement statement = mock(Statement.class);
    ResultSet rows = mock(ResultSet.class);
    when(connection.createStatement()).thenReturn(statement);
    // qualified with the user's own schema, so no search path can reach another one
    when(statement.executeQuery(contains("\"SYNC_USER\".CDB_UNPROTECTED"))).thenReturn(rows);
    when(rows.next()).thenReturn(true, false);
    when(rows.getString(1)).thenReturn("qa");

    // When / Then
    assertThat(new OracleEngine().unprotectionMarker(connection)).contains("qa");
  }

  @Test
  void unprotectionMarkerIsAbsentWhenTheTableCannotBeRead() throws SQLException {
    // Spec: README.md > Protected environments: a missing or invisible table protects
    // Given
    Connection connection = mock(Connection.class);
    when(connection.getSchema()).thenReturn("SYNC_USER");
    Statement statement = mock(Statement.class);
    when(connection.createStatement()).thenReturn(statement);
    when(statement.executeQuery(contains("CDB_UNPROTECTED"))).thenThrow(new SQLException("gone"));

    // When / Then
    assertThat(new OracleEngine().unprotectionMarker(connection)).isEmpty();
  }
}
