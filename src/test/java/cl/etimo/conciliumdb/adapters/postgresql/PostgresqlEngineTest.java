package cl.etimo.conciliumdb.adapters.postgresql;

import static cl.etimo.conciliumdb.Columns.pg;
import static cl.etimo.conciliumdb.Columns.pgNumeric;
import static cl.etimo.conciliumdb.Columns.postgresql;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.TypeFamily;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.db.Engines;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.postgresql.util.PSQLException;
import org.postgresql.util.ServerErrorMessage;

/** Contract: README.md > "Runtime and database support" (the PostgreSQL profile). */
class PostgresqlEngineTest {

  private final PostgresqlEngine engine = new PostgresqlEngine();

  /**
   * A connection whose catalog holds table public.t: id int8 primary key, amount a domain over
   * numeric(12,2), total generated.
   */
  private static Connection catalog() throws SQLException {
    Connection connection = mock(Connection.class);
    Statement statement = mock(Statement.class);
    when(connection.createStatement()).thenReturn(statement);
    ResultSet schema = mock(ResultSet.class);
    when(statement.executeQuery(contains("current_schema"))).thenReturn(schema);
    when(schema.getString(1)).thenReturn("public");
    ResultSet encoding = mock(ResultSet.class);
    when(statement.executeQuery(contains("server_encoding"))).thenReturn(encoding);
    when(encoding.getString(1)).thenReturn("UTF8");

    PreparedStatement describe = mock(PreparedStatement.class);
    when(connection.prepareStatement(contains("pg_attribute"))).thenReturn(describe);
    ResultSet columns = mock(ResultSet.class);
    when(describe.executeQuery()).thenReturn(columns);
    when(columns.next()).thenReturn(true, true, true, false);
    when(columns.getString("attname")).thenReturn("id", "amount", "total");
    when(columns.getString("full_type")).thenReturn("bigint", "money_amount", "numeric");
    when(columns.getString("base_type")).thenReturn("int8", "numeric", "numeric");
    when(columns.getInt("modifier")).thenReturn(-1, ((12 << 16) | 2) + 4, -1);
    when(columns.getBoolean("attnotnull")).thenReturn(true, false, false);
    when(columns.getBoolean("generated")).thenReturn(false, false, true);

    DatabaseMetaData metaData = mock(DatabaseMetaData.class);
    when(connection.getMetaData()).thenReturn(metaData);
    ResultSet primaryKey = mock(ResultSet.class);
    when(metaData.getPrimaryKeys(any(), any(), any())).thenReturn(primaryKey);
    when(primaryKey.next()).thenReturn(true, false);
    when(primaryKey.getInt("KEY_SEQ")).thenReturn(1);
    when(primaryKey.getString("COLUMN_NAME")).thenReturn("id");
    return connection;
  }

  @Test
  void engineNamePostgresqlSelectsThisProfile() {
    // Spec: README.md > Environment files (engine: postgresql)
    // Given / When / Then
    assertThat(Engines.engine("postgresql")).isInstanceOf(PostgresqlEngine.class);
    assertThat(engine.name()).isEqualTo("postgresql");
  }

  @Test
  void describesATableFromTheCatalogResolvingDomainsToTheirBaseType() throws SQLException {
    // Spec: README.md > Validation (tables, columns and keys are read from the dictionary)
    // Given
    Connection connection = catalog();
    // When
    TableDescription table = engine.describe(connection, null, "t").orElseThrow();
    // Then
    assertThat(table.schema()).isEqualTo("public");
    assertThat(table.primaryKey()).containsExactly("id");
    assertThat(table.column("id").orElseThrow().nullable()).isFalse();
    ColumnType amount = table.column("amount").orElseThrow().type();
    assertThat(amount.typeName()).isEqualTo("money_amount");
    assertThat(amount.digits()).isEqualTo(12);
    assertThat(amount.scale()).isEqualTo(2);
    assertThat(table.column("total").orElseThrow().generated()).isTrue();
    verify(connection.getMetaData()).getPrimaryKeys(null, "public", "t");
  }

  @Test
  void numericModifiersDecodeToPrecisionAndScaleNegativeScaleIncluded() {
    // Spec: README.md > Comparing values (numbers the target would round)
    // Given / When
    ColumnType money = pgNumeric(12, 2);
    ColumnType hundreds = pgNumeric(5, -2);
    // Then
    assertThat(money.digits()).isEqualTo(12);
    assertThat(money.scale()).isEqualTo(2);
    assertThat(hundreds.digits()).isEqualTo(5);
    assertThat(hundreds.scale()).isEqualTo(-2);
    assertThat(pg("numeric").scale()).isNull();
  }

  @Test
  void eachCatalogTypeMapsToItsCanonicalFamily() {
    // Spec: README.md > Comparing values (types by family)
    // Given / When / Then
    assertThat(postgresql("character(5)", "bpchar", 9).type().fixedLength()).isTrue();
    assertThat(pg("text").lob()).isFalse();
    assertThat(pg("bytea").lob()).isFalse();
    assertThat(pg("text").emptyIsNull()).isFalse();
    assertThat(pg("int4").scale()).isZero();
    assertThat(pg("float4").single()).isTrue();
    assertThat(pg("date").dateOnly()).isTrue();
    assertThat(pg("timestamp").fractionDigits()).isEqualTo(6);
    assertThat(postgresql("timestamp(2) without time zone", "timestamp", 2).type().fractionDigits())
        .isEqualTo(2);
    assertThat(pg("timestamptz").family()).isEqualTo(TypeFamily.DATE_TIME_ZONE);
    assertThat(pg("bool").family()).isEqualTo(TypeFamily.BOOLEAN);
    assertThat(pg("jsonb").family()).isEqualTo(TypeFamily.ENGINE_SPECIFIC);
    assertThat(pg("uuid").family()).isEqualTo(TypeFamily.ENGINE_SPECIFIC);
  }

  @Test
  void theReadOrdersTextByTheCCollationAndPrependsTheHint() {
    // Spec: README.md > Key order (PostgreSQL: COLLATE "C"), DEC-017 (pg_hint_plan)
    // Given
    TableDescription.Column name = postgresql("text", "text", -1);
    TableDescription.Column at =
        new TableDescription.Column("at", pg("timestamptz"), false, false, null, null);
    // When
    String sql =
        ReadQuery.sql(
            engine, "s", "t", List.of(name, at), List.of(name, at), null, "SeqScan(t)", true);
    // Then
    assertThat(sql)
        .isEqualTo(
            "/*+ SeqScan(t) */ SELECT \"c\", \"at\", tableoid::text || '/' || ctid::text"
                + " FROM \"s\".\"t\" ORDER BY \"c\" COLLATE \"C\" NULLS FIRST, \"at\" NULLS FIRST");
  }

  @Test
  void aNumericNanOrInfinityFailsWithoutItsValueAndOtherNumbersAreExact() throws SQLException {
    // Spec: README.md > Comparing values (PostgreSQL numeric NaN and infinities)
    // Given
    ResultSet rows = mock(ResultSet.class);
    when(rows.getString(1)).thenReturn("NaN");
    when(rows.getString(2)).thenReturn("-Infinity");
    when(rows.getString(3)).thenReturn("12345678901234567890.123456789");
    when(rows.getString(4)).thenReturn(null);
    ColumnType numeric = pg("numeric");
    // When / Then
    assertThatThrownBy(() -> engine.read(rows, 1, numeric)).isInstanceOf(ValueException.class);
    assertThatThrownBy(() -> engine.read(rows, 2, numeric)).isInstanceOf(ValueException.class);
    assertThat(engine.read(rows, 3, numeric))
        .isEqualTo(new BigDecimal("12345678901234567890.123456789"));
    assertThat(engine.read(rows, 4, numeric)).isNull();
  }

  @Test
  void aTimestampWithTimeZoneIsReadAsItsInstantAndWrittenInUtc() throws SQLException {
    // Spec: README.md > Comparing values (timestamps with time zone as instants)
    // Given
    ResultSet rows = mock(ResultSet.class);
    when(rows.getObject(1, OffsetDateTime.class))
        .thenReturn(OffsetDateTime.of(2026, 6, 1, 9, 0, 0, 0, ZoneOffset.ofHours(-3)));
    PreparedStatement statement = mock(PreparedStatement.class);
    Instant noon = Instant.parse("2026-06-01T12:00:00Z");
    // When
    Object read = engine.read(rows, 1, pg("timestamptz"));
    engine.bind(statement, 1, noon, pg("timestamptz"));
    // Then
    assertThat(read).isEqualTo(noon);
    verify(statement).setObject(1, OffsetDateTime.of(2026, 6, 1, 12, 0, 0, 0, ZoneOffset.UTC));
  }

  @Test
  void aDateIsBoundAsALocalDate() throws SQLException {
    // Spec: README.md > Comparing values (dates free of the JVM's time zone)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    engine.bind(statement, 1, java.time.LocalDateTime.of(2026, 2, 3, 0, 0), pg("date"));
    // Then
    verify(statement).setObject(1, java.time.LocalDate.of(2026, 2, 3));
  }

  @Test
  void engineSpecificValuesAreWrittenFromTextCastToTheirType() {
    // Spec: README.md > Type conversions (engine-specific types within one engine)
    // Given / When / Then
    assertThat(engine.placeholder(postgresql("jsonb", "jsonb", -1).type()))
        .isEqualTo("CAST(? AS jsonb)");
    assertThat(engine.placeholder(postgresql("character varying(10)[]", "_varchar", -1).type()))
        .isEqualTo("CAST(? AS character varying(10)[])");
    assertThat(engine.placeholder(pg("text"))).isEqualTo("?");
  }

  @Test
  void theRowLocatorIsThePhysicalTableAndTheCtid() throws SQLException {
    // Spec: README.md > How the merge works (target rows by locator)
    // Given
    PreparedStatement statement = mock(PreparedStatement.class);
    // When
    int next = engine.bindLocator(statement, 5, "16384/(0,7)");
    // Then
    assertThat(engine.locatorMatches())
        .isEqualTo("ctid = CAST(? AS tid) AND tableoid = CAST(? AS oid)");
    assertThat(next).isEqualTo(7);
    verify(statement).setString(5, "(0,7)");
    verify(statement).setString(6, "16384");
  }

  @Test
  void charKeysIgnoreTrailingBlanksAndOtherTextComparesByCodePoint() {
    // Spec: README.md > Key order (fixed-length text)
    // Given
    ColumnType character = postgresql("character(5)", "bpchar", 9).type();
    // When / Then
    assertThat(engine.keyComparator(character).compare("a", "a   ")).isZero();
    assertThat(engine.keyComparator(pg("text")).compare("a", "a ")).isNegative();
    assertThat(engine.keyOrderExpression(pg("int8"), "\"id\"")).isEqualTo("\"id\"");
  }

  /** An error as the server sends it: one field per code letter, ended by a zero character. */
  private static SQLException serverError(String... fields) {
    return new PSQLException(new ServerErrorMessage(String.join("\0", fields) + "\0"));
  }

  @Test
  void errorNamesComeFromTheServersFieldsNeverFromTheMessage() {
    // Spec: README.md > Errors, repeatability and observability
    // Given
    SQLException unique = serverError("SERROR", "C23505", "Mduplicate key value", "ntable_v_key");
    SQLException nulls = serverError("SERROR", "C23502", "Mnull value", "cv");
    SQLException value =
        serverError(
            "SERROR",
            "C22P02",
            "Minvalid input syntax: \"constraint \"private-row-value\"\"",
            "nignored");
    SQLException plain = new SQLException("violates constraint \"private-row-value\"", "23505");

    // Then
    assertThat(engine.errorSubject(unique)).contains("constraint table_v_key");
    assertThat(engine.errorSubject(nulls)).contains("column v");
    assertThat(engine.errorSubject(value)).isEmpty();
    assertThat(engine.errorSubject(plain)).isEmpty();
  }

  @Test
  void unprotectionMarkerIsTheEnvironmentNamedByTheSingleRowOfTheTable() throws SQLException {
    // Spec: README.md > Protected environments (unprotection marker), DEC-031
    // Given
    Connection connection = mock(Connection.class);
    DatabaseMetaData metadata = mock(DatabaseMetaData.class);
    when(connection.getMetaData()).thenReturn(metadata);
    when(metadata.getUserName()).thenReturn("sync_user");
    Statement statement = mock(Statement.class);
    ResultSet rows = mock(ResultSet.class);
    when(connection.createStatement()).thenReturn(statement);
    // qualified with the user's own schema, so no search path can reach another one
    when(statement.executeQuery(contains("\"sync_user\".CDB_UNPROTECTED"))).thenReturn(rows);
    when(rows.next()).thenReturn(true, false);
    when(rows.getString(1)).thenReturn("qa");

    // When / Then
    assertThat(new PostgresqlEngine().unprotectionMarker(connection)).contains("qa");
  }

  @Test
  void unprotectionMarkerIsAbsentWhenTheTableCannotBeRead() throws SQLException {
    // Spec: README.md > Protected environments: a missing or invisible table protects
    // Given
    Connection connection = mock(Connection.class);
    DatabaseMetaData metadata = mock(DatabaseMetaData.class);
    when(connection.getMetaData()).thenReturn(metadata);
    when(metadata.getUserName()).thenReturn("sync_user");
    Statement statement = mock(Statement.class);
    when(connection.createStatement()).thenReturn(statement);
    when(statement.executeQuery(contains("CDB_UNPROTECTED"))).thenThrow(new SQLException("gone"));

    // When / Then
    assertThat(new PostgresqlEngine().unprotectionMarker(connection)).isEmpty();
  }
}
