package cl.etimo.conciliumdb.integration.cross;

import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.assertAlteredByTheDatabase;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.assertCarried;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.assertRefused;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.column;
import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Column;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Database;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Transfer;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Contract: README.md > "Comparing values" across engines: a value of each type family goes from a
 * real column of one engine into a real column of the same family on the other, in both directions,
 * and comes back as the target holds it, so that the merge finds it in sync; a value the target
 * would alter fails instead. Opt-in: {@code mvn test -Pcross-engine-integration} (needs Docker).
 */
@Tag("cross_engine_integration")
class CrossValueRoundTripTest {

  private static Database oracle;
  private static Database postgresql;

  @BeforeAll
  static void start() throws SQLException {
    oracle = CrossDatabases.oracle();
    postgresql = CrossDatabases.postgresql();
  }

  @Test
  void textKeepsItsCodePointsBlanksAndControlCharacters() throws SQLException {
    // Spec: README.md > Comparing values (Text by code points)
    // Given
    Column varchar2 = column(oracle, "VARCHAR2(100 CHAR)");
    Column text = column(postgresql, "text");
    Object[] values = {"abc", "ab  ", "é😀～ñ", "a\tb\n", " ", null};
    // When / Then
    assertCarried(varchar2, text, values);
    assertCarried(text, varchar2, values);
    assertCarried(column(oracle, "NVARCHAR2(20)"), column(postgresql, "varchar(20)"), "é😀～ñ");
    assertCarried(column(postgresql, "varchar(20)"), column(oracle, "NVARCHAR2(20)"), "é😀～ñ");
  }

  @Test
  void anEmptyPostgresqlTextIsNullInOracle() throws SQLException {
    // Spec: README.md > Comparing values (Oracle '' is NULL)
    // Given / When
    Transfer transfer =
        assertCarried(column(postgresql, "text"), column(oracle, "VARCHAR2(10 CHAR)"), "");
    // Then
    assertThat(transfer.target()).containsExactly((Object) null);
  }

  @Test
  void fixedLengthTextComparesWithoutItsTrailingBlanksAndStaysBlankWhenAllBlank()
      throws SQLException {
    // Spec: README.md > Comparing values (CHAR trailing blanks; an all-blank value is not empty)
    // Given
    Column oracleChar = column(oracle, "CHAR(5 CHAR)");
    Column postgresqlChar = column(postgresql, "char(5)");
    // When / Then
    assertCarried(oracleChar, postgresqlChar, "ab", "     ", "a\t", null);
    Transfer transfer = assertCarried(postgresqlChar, oracleChar, "ab", "  ", "", null);
    assertThat(transfer.target().get(1)).isEqualTo("     ");
    assertThat(transfer.target().get(2)).isEqualTo("     ");
  }

  @Test
  void largeObjectsGoWholeAndAnEmptyOneStaysEmpty() throws SQLException {
    // Spec: README.md > Comparing values (LOBs; an empty CLOB or BLOB is not NULL)
    // Given
    String longText = "x".repeat(20_000) + "😀";
    byte[] longBytes = new byte[100_000];
    for (int i = 0; i < longBytes.length; i++) {
      longBytes[i] = (byte) i;
    }
    // When / Then
    assertCarried(column(oracle, "CLOB"), column(postgresql, "text"), longText, "", null);
    assertCarried(column(postgresql, "text"), column(oracle, "CLOB"), longText, "", null);
    assertCarried(column(oracle, "NCLOB"), column(postgresql, "text"), longText);
    assertCarried(column(oracle, "BLOB"), column(postgresql, "bytea"), longBytes, new byte[0]);
    assertCarried(column(postgresql, "bytea"), column(oracle, "BLOB"), longBytes, new byte[0]);
  }

  @Test
  void textThatAPostgresqlVarcharWouldCutFails() throws SQLException {
    // Spec: README.md > Comparing values (a value longer than varchar(n) fails)
    // Given
    Column varchar2 = column(oracle, "VARCHAR2(10 CHAR)");
    Column varchar3 = column(postgresql, "varchar(3)");
    // When / Then: PostgreSQL would drop the excess trailing blanks without an error
    assertRefused(varchar2, varchar3, "ab   ");
    assertAlteredByTheDatabase(varchar3, "ab   ");
  }

  @Test
  void exactNumbersKeepTheirValueAcrossPrecisionsAndScales() throws SQLException {
    // Spec: README.md > Comparing values (Exact numbers by value)
    // Given
    BigDecimal digits38 = new BigDecimal("12345678901234567890123456789012345678");
    Object[] unconstrained = {
      BigDecimal.ZERO,
      new BigDecimal("-1.5"),
      digits38,
      new BigDecimal("-0.000000000000000000000000000001"),
      new BigDecimal("1E-130"),
      new BigDecimal("9.99E125"),
      null
    };
    // When / Then
    assertCarried(column(oracle, "NUMBER"), column(postgresql, "numeric"), unconstrained);
    assertCarried(column(postgresql, "numeric"), column(oracle, "NUMBER"), unconstrained);
    Object[] money = {new BigDecimal("12345678.91"), new BigDecimal("-0.5"), BigDecimal.ZERO};
    assertCarried(column(oracle, "NUMBER(10,2)"), column(postgresql, "numeric(10,2)"), money);
    assertCarried(column(postgresql, "numeric(10,2)"), column(oracle, "NUMBER(10,2)"), money);
    Object[] longs = {new BigDecimal(Long.MAX_VALUE), new BigDecimal(Long.MIN_VALUE)};
    assertCarried(column(oracle, "NUMBER(19)"), column(postgresql, "bigint"), longs);
    assertCarried(column(postgresql, "bigint"), column(oracle, "NUMBER(19)"), longs);
    Object[] hundreds = {new BigDecimal("1234500"), new BigDecimal("-100")};
    assertCarried(column(oracle, "NUMBER(5,-2)"), column(postgresql, "numeric(5,-2)"), hundreds);
    assertCarried(column(postgresql, "numeric(5,-2)"), column(oracle, "NUMBER(5,-2)"), hundreds);
  }

  @Test
  void aNumberTheTargetWouldRoundFails() throws SQLException {
    // Spec: README.md > Comparing values (more digits than the target's scale or precision)
    // Given
    Column oracleCents = column(oracle, "NUMBER(10,2)");
    Column postgresqlCents = column(postgresql, "numeric(10,2)");
    BigDecimal thousandths = new BigDecimal("1.234");
    // When / Then: each database would round it without an error
    assertRefused(column(postgresql, "numeric(10,3)"), oracleCents, thousandths);
    assertAlteredByTheDatabase(oracleCents, thousandths);
    assertRefused(column(oracle, "NUMBER(10,3)"), postgresqlCents, thousandths);
    assertAlteredByTheDatabase(postgresqlCents, thousandths);
    assertRefused(
        column(postgresql, "numeric"),
        column(oracle, "NUMBER"),
        new BigDecimal("123456789012345678901234567890123456789"));
  }

  @Test
  void binaryFloatingPointKeepsEveryBitNaNAndTheInfinities() throws SQLException {
    // Spec: README.md > Comparing values (Binary floating point bit for bit)
    // Given
    Object[] doubles = {
      0.1d,
      -1.5d,
      Double.NaN,
      Double.POSITIVE_INFINITY,
      Double.NEGATIVE_INFINITY,
      Double.MAX_VALUE,
      Double.MIN_NORMAL,
      null
    };
    Object[] floats = {(double) 0.1f, Double.NaN, (double) Float.MAX_VALUE, (double) -2.5f};
    // When / Then
    assertCarried(column(oracle, "BINARY_DOUBLE"), column(postgresql, "float8"), doubles);
    assertCarried(column(postgresql, "float8"), column(oracle, "BINARY_DOUBLE"), doubles);
    assertCarried(column(oracle, "BINARY_FLOAT"), column(postgresql, "float4"), floats);
    assertCarried(column(postgresql, "float4"), column(oracle, "BINARY_FLOAT"), floats);
  }

  @Test
  void aDoubleThatASingleWouldRoundFails() throws SQLException {
    // Spec: README.md > Comparing values (no silent alteration)
    // Given
    Column binaryFloat = column(oracle, "BINARY_FLOAT");
    // When / Then
    assertRefused(column(postgresql, "float8"), binaryFloat, 0.1d);
    assertAlteredByTheDatabase(binaryFloat, 0.1d);
    assertRefused(column(oracle, "BINARY_DOUBLE"), column(postgresql, "float4"), 0.1d);
  }

  @Test
  void datesAndTimestampsKeepTheirLocalDateTimeWhateverTheTimeZone() throws SQLException {
    // Spec: README.md > Comparing values (local date-times, never through the JVM time zone)
    // Given: a time missing in daylight saving time zones, and the ends of the range
    Object[] timestamps = {
      LocalDateTime.of(2026, 11, 27, 13, 45, 0, 123_456_000),
      LocalDateTime.of(2026, 3, 29, 2, 30),
      LocalDateTime.of(1900, 1, 1, 0, 0),
      LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000),
      null
    };
    LocalDateTime seconds = LocalDateTime.of(2026, 11, 27, 13, 45, 7);
    LocalDateTime midnight = LocalDateTime.of(2026, 11, 27, 0, 0);
    // When / Then
    assertCarried(column(oracle, "TIMESTAMP(6)"), column(postgresql, "timestamp(6)"), timestamps);
    assertCarried(column(postgresql, "timestamp(6)"), column(oracle, "TIMESTAMP(6)"), timestamps);
    assertCarried(column(oracle, "DATE"), column(postgresql, "timestamp(0)"), seconds, midnight);
    assertCarried(column(postgresql, "timestamp(0)"), column(oracle, "DATE"), seconds, midnight);
    assertCarried(column(oracle, "DATE"), column(postgresql, "date"), midnight);
    assertCarried(column(postgresql, "date"), column(oracle, "DATE"), midnight);
  }

  @Test
  void aTimeOfDayOrAFractionTheTargetCannotHoldFails() throws SQLException {
    // Spec: README.md > Comparing values (a time of day or a fraction the target cannot hold)
    // Given
    Column oracleDate = column(oracle, "DATE");
    Column postgresqlMicros = column(postgresql, "timestamp(6)");
    LocalDateTime micros = LocalDateTime.of(2026, 11, 27, 13, 45, 0, 123_456_000);
    LocalDateTime nanos = LocalDateTime.of(2026, 11, 27, 13, 45, 0, 123_456_789);
    // When / Then: each database would drop or round it without an error
    assertRefused(postgresqlMicros, oracleDate, micros);
    assertAlteredByTheDatabase(oracleDate, micros);
    assertRefused(column(oracle, "TIMESTAMP(9)"), postgresqlMicros, nanos);
    assertAlteredByTheDatabase(postgresqlMicros, nanos);
    assertRefused(oracleDate, column(postgresql, "date"), LocalDateTime.of(2026, 11, 27, 10, 0));
  }

  @Test
  void timestampsWithTimeZoneKeepTheirInstant() throws SQLException {
    // Spec: README.md > Comparing values (Timestamps with time zone as instants)
    // Given
    Object[] instants = {
      Instant.parse("2026-06-01T12:00:00.123456Z"),
      Instant.parse("1999-12-31T23:59:59.999999Z"),
      Instant.parse("1970-01-01T00:00:00Z"),
      null
    };
    // When / Then
    assertCarried(
        column(oracle, "TIMESTAMP(6) WITH TIME ZONE"), column(postgresql, "timestamptz"), instants);
    assertCarried(
        column(postgresql, "timestamptz"), column(oracle, "TIMESTAMP(6) WITH TIME ZONE"), instants);
    assertCarried(
        column(oracle, "TIMESTAMP(6) WITH LOCAL TIME ZONE"),
        column(postgresql, "timestamptz"),
        instants);
  }

  @Test
  void binaryKeepsEveryByteAndAnEmptyRawIsNull() throws SQLException {
    // Spec: README.md > Comparing values (Binary byte for byte; Oracle empty RAW is NULL)
    // Given
    Object[] bytes = {new byte[] {0x00, (byte) 0xff, 0x7f, (byte) 0x80}, null};
    // When / Then
    assertCarried(column(oracle, "RAW(16)"), column(postgresql, "bytea"), bytes);
    assertCarried(column(postgresql, "bytea"), column(oracle, "RAW(16)"), bytes);
    Transfer empty =
        assertCarried(column(postgresql, "bytea"), column(oracle, "RAW(16)"), new byte[0]);
    assertThat(empty.target()).containsExactly((Object) null);
  }

  @Test
  void booleansKeepTheirValue() throws SQLException {
    // Spec: README.md > Comparing values (Boolean, Oracle 23ai BOOLEAN)
    // Given
    Object[] booleans = {true, false, null};
    // When / Then
    assertCarried(column(oracle, "BOOLEAN"), column(postgresql, "boolean"), booleans);
    assertCarried(column(postgresql, "boolean"), column(oracle, "BOOLEAN"), booleans);
  }
}
