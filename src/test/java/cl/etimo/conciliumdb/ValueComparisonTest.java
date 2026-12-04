package cl.etimo.conciliumdb;

import static cl.etimo.conciliumdb.Columns.ora;
import static cl.etimo.conciliumdb.Columns.oracleIn;
import static cl.etimo.conciliumdb.Columns.pg;
import static cl.etimo.conciliumdb.Columns.pgNumeric;
import static cl.etimo.conciliumdb.Columns.pgTimestamp;
import static cl.etimo.conciliumdb.Columns.postgresql;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.core.Values;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDateTime;
import org.junit.jupiter.api.Test;

/** Contract: README.md > "Comparing values" (DEC-007), values as the target stores them. */
class ValueComparisonTest {

  private static final ColumnType PG_TEXT = pg("text");
  private static final ColumnType ORA_VARCHAR = ora("VARCHAR2");

  private static Object toTarget(Object value, ColumnType source, ColumnType target) {
    return Values.toTarget(value, source, target);
  }

  private static void assertAltered(Object value, ColumnType source, ColumnType target) {
    assertThatThrownBy(() -> toTarget(value, source, target)).isInstanceOf(ValueException.class);
  }

  @Test
  void anEmptyTextIntoOracleIsNullAndEqualToANull() {
    // Spec: README.md > Comparing values (Oracle stores '' as NULL)
    // Given an empty PostgreSQL text
    // When it is taken to an Oracle VARCHAR2
    Object stored = toTarget("", PG_TEXT, ORA_VARCHAR);
    // Then it is NULL, and stays an empty string in PostgreSQL
    assertThat(Values.equal(stored, null)).isTrue();
    assertThat(toTarget("", ORA_VARCHAR, PG_TEXT)).isEqualTo("");
    assertThat(Values.equal("", null)).isFalse();
  }

  @Test
  void fixedLengthTextComparesWithoutItsTrailingBlanks() {
    // Spec: README.md > Comparing values (CHAR padding)
    // Given / When
    Object oracleChar = toTarget("ab", PG_TEXT, ora("CHAR"));
    Object pgChar = toTarget("ab   ", ORA_VARCHAR, pg("bpchar"));
    // Then
    assertThat(oracleChar).isEqualTo("ab");
    assertThat(Values.equal(pgChar, Values.stored("ab", pg("bpchar")))).isTrue();
    // a trailing tab is not a blank
    assertThat(toTarget("ab\t", ORA_VARCHAR, pg("bpchar"))).isEqualTo("ab\t");
    // a variable-length column keeps its blanks
    assertThat(toTarget("ab  ", ORA_VARCHAR, PG_TEXT)).isEqualTo("ab  ");
  }

  @Test
  void textLongerThanAPostgresqlVarcharFailsInsteadOfLosingItsTrailingBlanks() {
    // Spec: README.md > Comparing values (PostgreSQL varchar(n) would drop the excess blanks)
    // Given a varchar(2) target
    ColumnType varchar2 = postgresql("character varying(2)", "varchar", 2 + 4).type();
    // When / Then: 'ab ' would be stored as 'ab', so it fails; two code points fit
    assertAltered("ab ", ORA_VARCHAR, varchar2);
    assertThat(toTarget("a ", ORA_VARCHAR, varchar2)).isEqualTo("a ");
    assertThat(toTarget("😀é", ORA_VARCHAR, varchar2)).isEqualTo("😀é");
    // varchar without a length and char(n) have no such check
    assertThat(toTarget("ab   ", ORA_VARCHAR, pg("varchar"))).isEqualTo("ab   ");
    assertThat(toTarget("ab   ", ORA_VARCHAR, postgresql("character(2)", "bpchar", 2 + 4).type()))
        .isEqualTo("ab");
  }

  @Test
  void anAllBlankValueIntoOracleCharStaysANonNullBlank() {
    // Spec: README.md > Comparing values (CHAR padding; only '' is NULL on Oracle)
    // Given an all-blank source value and the same value read back blank-padded
    // When
    Object written = toTarget("  ", PG_TEXT, ora("CHAR"));
    Object readBack = Values.stored("     ", ora("CHAR"));
    // Then it is written as a blank, never as '' (which Oracle would store as NULL)
    assertThat(written).isEqualTo(" ");
    assertThat(Values.equal(written, readBack)).isTrue();
    assertThat(toTarget("", PG_TEXT, ora("CHAR"))).isNull();
    // PostgreSQL char(n) stores '' as blanks too, and they compare equal
    assertThat(
            Values.equal(
                toTarget("", ORA_VARCHAR, pg("bpchar")), Values.stored("   ", pg("bpchar"))))
        .isTrue();
  }

  @Test
  void anEmptyLobIntoOracleStaysEmptyAndIsNotNull() {
    // Spec: README.md > Comparing values (an empty Oracle LOB is not NULL)
    // Given / When / Then
    assertThat(toTarget("", PG_TEXT, ora("CLOB"))).isEqualTo("");
    assertThat(toTarget("", PG_TEXT, ora("NCLOB"))).isEqualTo("");
    assertThat(toTarget(new byte[0], pg("bytea"), ora("BLOB"))).isEqualTo(new byte[0]);
    assertThat(Values.equal(toTarget("", PG_TEXT, ora("CLOB")), null)).isFalse();
  }

  @Test
  void zeroFitsEveryExactColumnWhateverItsPrecisionAndScale() {
    // Spec: README.md > Comparing values (a value read from the column itself always passes)
    // Given columns whose precision equals their scale, or whose scale is negative
    ColumnType fractionOnly = ora("NUMBER", 2, 2);
    ColumnType hundreds = pgNumeric(5, -2);
    // When / Then
    assertThat(
            Values.equal(
                toTarget(new BigDecimal("0.00"), pg("numeric"), fractionOnly), BigDecimal.ZERO))
        .isTrue();
    assertThat(Values.stored(new BigDecimal("0.00"), fractionOnly)).isEqualTo(BigDecimal.ZERO);
    assertThat(Values.stored(BigDecimal.ZERO, hundreds)).isEqualTo(BigDecimal.ZERO);
    assertThat(Values.stored(new BigDecimal("-0.0"), pgNumeric(2, 2))).isEqualTo(BigDecimal.ZERO);
    // the checks still apply to other values
    assertAltered(new BigDecimal("1"), pg("numeric"), fractionOnly);
    assertAltered(new BigDecimal("150"), ora("NUMBER"), hundreds);
    assertThat(Values.stored(new BigDecimal("1200"), hundreds)).isNotNull();
  }

  @Test
  void aCharacterTheTargetCharacterSetCannotHoldFails() {
    // Spec: README.md > Comparing values (character replacement is an alteration)
    // Given an Oracle VARCHAR2 in WE8MSWIN1252
    ColumnType latin = oracleIn("WE8MSWIN1252", "VARCHAR2", 100, null, null).type();
    // When / Then
    assertThat(toTarget("café €", PG_TEXT, latin)).isEqualTo("café €");
    assertAltered("Ω", PG_TEXT, latin);
    assertAltered("😀", PG_TEXT, latin);
    // a Unicode database holds every character
    assertThat(toTarget("Ω😀", PG_TEXT, ORA_VARCHAR)).isEqualTo("Ω😀");
  }

  @Test
  void aColumnInACharacterSetConciliumDbDoesNotKnowIsUnsupported() {
    // Spec: README.md > Comparing values (unknown character set)
    // Given / When
    var column = oracleIn("ZHS16GBK", "VARCHAR2", 100, null, null);
    // Then
    assertThat(column.unsupported()).contains("ZHS16GBK");
    assertThat(oracleIn("WE8MSWIN1252", "VARCHAR2", 100, null, null).unsupported()).isNull();
  }

  @Test
  void numbersAreEqualByValueWhateverTheirScale() {
    // Spec: README.md > Comparing values (1 = 1.00)
    // Given / When
    Object stored = toTarget(new BigDecimal("1.00"), pgNumeric(10, 2), ora("NUMBER"));
    // Then
    assertThat(Values.equal(stored, new BigDecimal("1"))).isTrue();
    assertThat(Values.equal(new BigDecimal("1.0"), new BigDecimal("1.01"))).isFalse();
    assertThat(Values.equal(new BigDecimal("0.000"), BigDecimal.ZERO)).isTrue();
  }

  @Test
  void aNumberTheTargetWouldRoundOrCouldNotHoldFails() {
    // Spec: README.md > Comparing values (no silent rounding)
    // Given / When / Then
    assertAltered(new BigDecimal("1.005"), pg("numeric"), ora("NUMBER", 10, 2));
    assertAltered(new BigDecimal("123456789.5"), pg("numeric"), ora("NUMBER", 10, 2));
    assertAltered(new BigDecimal("12345"), pg("numeric"), pgNumeric(4, 0));
    assertAltered(new BigDecimal("0.5"), ora("NUMBER"), pg("int4"));
    assertThat(toTarget(new BigDecimal("12345678.90"), pg("numeric"), ora("NUMBER", 10, 2)))
        .satisfies(v -> assertThat(Values.equal(v, new BigDecimal("12345678.9"))).isTrue());
    // trailing zeros beyond the scale are no digits lost
    assertThat(toTarget(new BigDecimal("1.5000"), pg("numeric"), ora("NUMBER", 10, 2))).isNotNull();
  }

  @Test
  void anUnconstrainedOracleNumberKeepsThirtyEightSignificantDigits() {
    // Spec: README.md > Comparing values (NUMBER without precision)
    // Given
    BigDecimal thirtyEight = new BigDecimal("1234567890123456789012345678901234567.8");
    BigDecimal thirtyNine = new BigDecimal("1234567890123456789012345678901234567.89");
    // When / Then
    assertThat(toTarget(thirtyEight, pg("numeric"), ora("NUMBER"))).isNotNull();
    assertAltered(thirtyNine, pg("numeric"), ora("NUMBER"));
    // PostgreSQL numeric without modifier holds it all
    assertThat(toTarget(thirtyNine, ora("NUMBER"), pg("numeric"))).isNotNull();
  }

  @Test
  void binaryFloatingPointIsComparedBitForBit() {
    // Spec: README.md > Comparing values (binary floating point)
    // Given / When / Then
    assertThat(Values.equal(Double.NaN, Double.NaN)).isTrue();
    assertThat(Values.equal(0.0d, -0.0d)).isFalse();
    assertThat(Values.equal(0.1d, 0.1d)).isTrue();
    assertThat(toTarget(0.1d, ora("BINARY_DOUBLE"), pg("float8"))).isEqualTo(0.1d);
    assertThat(toTarget((double) 0.1f, ora("BINARY_FLOAT"), pg("float4"))).isEqualTo((double) 0.1f);
  }

  @Test
  void aDoubleWithoutAnExactSinglePrecisionFormFailsIntoASingle() {
    // Spec: README.md > Comparing values (no silent rounding)
    // Given / When / Then
    assertAltered(0.1d, pg("float8"), ora("BINARY_FLOAT"));
    assertThat(toTarget(0.5d, pg("float8"), ora("BINARY_FLOAT"))).isEqualTo(0.5d);
    assertThat(toTarget(Double.NaN, pg("float8"), pg("float4"))).isEqualTo(Double.NaN);
  }

  @Test
  void aFractionOrTimeOfDayTheTargetCannotHoldFailsUnlessZero() {
    // Spec: README.md > Comparing values (dates and timestamps)
    // Given
    LocalDateTime withMicros = LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_456_000);
    LocalDateTime wholeSecond = LocalDateTime.of(2026, 1, 2, 3, 4, 5);
    // When / Then
    assertAltered(withMicros, pgTimestamp("timestamp", 6), ora("DATE"));
    assertThat(toTarget(wholeSecond, pgTimestamp("timestamp", 6), ora("DATE")))
        .isEqualTo(wholeSecond);
    assertAltered(withMicros, pgTimestamp("timestamp", 6), ora("TIMESTAMP(3)"));
    assertThat(
            toTarget(
                LocalDateTime.of(2026, 1, 2, 3, 4, 5, 123_000_000),
                pgTimestamp("timestamp", 6),
                ora("TIMESTAMP(3)")))
        .isNotNull();
    assertAltered(
        LocalDateTime.of(2026, 1, 2, 3, 4, 5, 1), ora("TIMESTAMP(9)"), pgTimestamp("timestamp", 6));
    assertAltered(wholeSecond, ora("DATE"), pg("date"));
  }

  @Test
  void instantsCompareAsTheSameMomentAndKeepTheirFractionRules() {
    // Spec: README.md > Comparing values (timestamps with time zone compare as instants)
    // Given
    Instant moment = Instant.parse("2026-06-01T12:00:00.123456Z");
    // When / Then
    assertThat(toTarget(moment, pgTimestamp("timestamptz", 6), ora("TIMESTAMP(6) WITH TIME ZONE")))
        .isEqualTo(moment);
    assertAltered(moment, pgTimestamp("timestamptz", 6), ora("TIMESTAMP(3) WITH TIME ZONE"));
  }

  @Test
  void emptyBinaryIntoOracleIsNull() {
    // Spec: README.md > Comparing values (Oracle stores an empty RAW as NULL)
    // Given / When / Then
    assertThat(toTarget(new byte[0], pg("bytea"), ora("RAW"))).isNull();
    assertThat(toTarget(new byte[0], ora("RAW"), pg("bytea"))).isEqualTo(new byte[0]);
    assertThat(Values.equal(new byte[] {1, 2}, new byte[] {1, 2})).isTrue();
    assertThat(Values.equal(new byte[] {1, 2}, new byte[] {1, 2, 0})).isFalse();
  }

  @Test
  void aFailedValueNamesTableColumnRowAndSideButNotTheValue() {
    // Spec: README.md > Comparing values (never the value); AGENTS.md > Security and data
    // Given
    BigDecimal salary = new BigDecimal("98765.4321");
    // When
    ValueException failure =
        catchValueException(() -> toTarget(salary, pg("numeric"), ora("NUMBER", 10, 2)));
    // Then
    assertThat(failure.getMessage()).doesNotContain("98765");
    assertThat(failure.at("PAYROLL", "SALARY", 42, "source").getMessage())
        .startsWith("Table 'PAYROLL', column 'SALARY', row 42 of the source")
        .doesNotContain("98765");
  }

  private static ValueException catchValueException(Runnable action) {
    try {
      action.run();
    } catch (ValueException e) {
      return e;
    }
    throw new AssertionError("expected a ValueException");
  }
}
