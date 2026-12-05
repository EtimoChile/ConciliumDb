package cl.etimo.conciliumdb;

import static cl.etimo.conciliumdb.Columns.ora;
import static cl.etimo.conciliumdb.Columns.pg;
import static cl.etimo.conciliumdb.Columns.pgNumeric;
import static cl.etimo.conciliumdb.Columns.pgTimestamp;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.core.TypeConversions;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.core.Values;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.TimeZone;
import org.junit.jupiter.api.Test;

/** Contract: README.md > "Type conversions" (DEC-020), each pair of the matrix both ways. */
class TypeConversionTest {

  private static final ColumnType ORA_NUMBER_1 = ora("NUMBER", 1, 0);
  private static final ColumnType ORA_NUMBER_10_2 = ora("NUMBER", 10, 2);
  private static final ColumnType ORA_NUMBER = ora("NUMBER");
  private static final ColumnType ORA_VARCHAR = ora("VARCHAR2");
  private static final ColumnType ORA_DATE = ora("DATE");
  private static final ColumnType ORA_TIMESTAMP = ora("TIMESTAMP(6)", null, 6);
  private static final ColumnType PG_BOOL = pg("bool");
  private static final ColumnType PG_FLOAT8 = pg("float8");
  private static final ColumnType PG_FLOAT4 = pg("float4");
  private static final ColumnType PG_TEXT = pg("text");
  private static final ColumnType PG_DATE = pg("date");

  private static Object convert(Object value, ColumnType source, ColumnType target) {
    return Values.toTarget(value, source, target);
  }

  private static void assertInexact(Object value, ColumnType source, ColumnType target) {
    assertThatThrownBy(() -> convert(value, source, target)).isInstanceOf(ValueException.class);
  }

  @Test
  void booleanBecomesOneOrZeroAndBack() {
    // Spec: README.md > Type conversions (Boolean <-> Exact number)
    // Given a PostgreSQL boolean and an Oracle NUMBER(1)
    // When
    Object one = convert(true, PG_BOOL, ORA_NUMBER_1);
    Object zero = convert(false, PG_BOOL, ORA_NUMBER_1);
    Object yes = convert(new BigDecimal("1"), ORA_NUMBER_1, PG_BOOL);
    Object no = convert(new BigDecimal("0.00"), ORA_NUMBER_1, PG_BOOL);
    // Then
    assertThat(Values.equal(one, BigDecimal.ONE)).isTrue();
    assertThat(Values.equal(zero, BigDecimal.ZERO)).isTrue();
    assertThat(yes).isEqualTo(true);
    assertThat(no).isEqualTo(false);
  }

  @Test
  void aNumberOtherThanOneOrZeroDoesNotBecomeABoolean() {
    // Spec: README.md > Type conversions (any other number fails)
    // Given / When / Then
    assertInexact(new BigDecimal("2"), ORA_NUMBER_1, PG_BOOL);
    assertInexact(new BigDecimal("-1"), ORA_NUMBER_1, PG_BOOL);
  }

  @Test
  void anExactNumberBecomesBinaryFloatingPointOnlyWhenHeldExactly() {
    // Spec: README.md > Type conversions (Exact number -> Binary floating point)
    // Given / When
    Object half = convert(new BigDecimal("0.5"), ORA_NUMBER, PG_FLOAT8);
    // Then
    assertThat(half).isEqualTo(0.5d);
    assertInexact(new BigDecimal("0.1"), ORA_NUMBER, PG_FLOAT8);
    // 2^24 + 1 is exact in a double but not in a float
    assertThat(convert(new BigDecimal("16777217"), ORA_NUMBER, PG_FLOAT8)).isEqualTo(16777217d);
    assertInexact(new BigDecimal("16777217"), ORA_NUMBER, PG_FLOAT4);
  }

  @Test
  void binaryFloatingPointBecomesAnExactNumberThroughItsShortestDecimal() {
    // Spec: README.md > Type conversions (Binary floating point -> Exact number)
    // Given / When
    Object tenth = convert(0.1d, PG_FLOAT8, ORA_NUMBER_10_2);
    Object singleTenth = convert((double) 0.1f, PG_FLOAT4, ORA_NUMBER_10_2);
    // Then
    assertThat(Values.equal(tenth, new BigDecimal("0.1"))).isTrue();
    assertThat(Values.equal(singleTenth, new BigDecimal("0.1"))).isTrue();
  }

  @Test
  void floatingPointThatDoesNotFitTheTargetOrHasNoNumberFails() {
    // Spec: README.md > Type conversions (must fit; NaN and the infinities fail)
    // Given / When / Then
    assertInexact(0.125d, PG_FLOAT8, ORA_NUMBER_10_2);
    assertInexact(Double.NaN, PG_FLOAT8, ORA_NUMBER);
    assertInexact(Double.POSITIVE_INFINITY, PG_FLOAT8, ORA_NUMBER);
    assertInexact(Double.NEGATIVE_INFINITY, PG_FLOAT8, ORA_NUMBER);
    // no number holds the sign of -0.0
    assertInexact(-0.0d, PG_FLOAT8, ORA_NUMBER);
  }

  @Test
  void anExactNumberBecomesPlainTextWithItsStoredScale() {
    // Spec: README.md > Type conversions (Exact number -> Text)
    // Given / When / Then
    assertThat(convert(new BigDecimal("12345"), ORA_NUMBER, PG_TEXT)).isEqualTo("12345");
    assertThat(convert(new BigDecimal("-1234.5"), ORA_NUMBER_10_2, PG_TEXT)).isEqualTo("-1234.50");
    assertThat(convert(new BigDecimal("1E+3"), ORA_NUMBER, PG_TEXT)).isEqualTo("1000");
    assertThat(convert(new BigDecimal("0.00000001"), ORA_NUMBER, PG_TEXT)).isEqualTo("0.00000001");
    assertThat(convert(new BigDecimal("1.50"), pgNumeric(10, 2), ORA_VARCHAR)).isEqualTo("1.50");
  }

  @Test
  void numericTextBecomesAnExactNumberInAnyPlainOrExponentNotation() {
    // Spec: README.md > Type conversions (Text -> Exact number)
    // Given / When / Then
    String[][] cases = {
      {"12345", "12345"},
      {"-1234.50", "-1234.5"},
      {"+1", "1"},
      {"01", "1"},
      {"1e3", "1000"},
      {"1E-2", "0.01"},
      {".5", "0.5"},
      {"5.", "5"},
      {"-0", "0"},
      {"-0.00", "0"},
    };
    for (String[] c : cases) {
      assertThat(Values.equal(convert(c[0], PG_TEXT, ORA_NUMBER), new BigDecimal(c[1])))
          .as(c[0])
          .isTrue();
    }
    assertThat(Values.equal(convert("0.5", ORA_VARCHAR, pgNumeric(5, 1)), new BigDecimal("0.5")))
        .isTrue();
  }

  @Test
  void numericTextKeepsItsValueWhateverTheTargetsScale() {
    // Spec: README.md > Type conversions (Text -> Exact number, the value must fit)
    // Given / When / Then: trailing zeros are not part of the value
    assertThat(Values.equal(convert("1.20", PG_TEXT, pgNumeric(10, 1)), new BigDecimal("1.2")))
        .isTrue();
    assertThat(Values.equal(convert("1", PG_TEXT, pgNumeric(10, 2)), BigDecimal.ONE)).isTrue();
    assertThat(Values.equal(convert("1.0", PG_TEXT, ORA_NUMBER_1), BigDecimal.ONE)).isTrue();
    assertThat(Values.equal(convert("100.0", PG_TEXT, pgNumeric(5, -2)), new BigDecimal("100")))
        .isTrue();
    // a digit the target would round away, or more digits than its precision, fail
    assertInexact("1.25", PG_TEXT, pgNumeric(10, 1));
    assertInexact("123", PG_TEXT, pgNumeric(5, -2));
    assertInexact("10", PG_TEXT, ORA_NUMBER_1);
  }

  @Test
  void textThatIsNotANumberFails() {
    // Spec: README.md > Type conversions (blanks, grouping, locale separators, words fail)
    // Given / When / Then
    for (String text :
        new String[] {
          " 1",
          "1 ",
          "1,000",
          "1.000,5",
          "1,5",
          "",
          "-",
          ".",
          "+-1",
          "1e",
          "e3",
          "1e3.5",
          "abc",
          "NaN",
          "Infinity",
          "0x1F",
          "١٢٣",
          "1e9999999999"
        }) {
      assertInexact(text, PG_TEXT, ORA_NUMBER);
    }
  }

  @Test
  void binaryFloatingPointBecomesItsShortestTextAndBack() {
    // Spec: README.md > Type conversions (Binary floating point <-> Text)
    // Given / When / Then
    assertThat(convert(0.1d, PG_FLOAT8, ORA_VARCHAR)).isEqualTo("0.1");
    assertThat(convert(4.9E-324d, PG_FLOAT8, ORA_VARCHAR)).isEqualTo("4.9E-324");
    assertThat(convert(Double.NaN, PG_FLOAT8, ORA_VARCHAR)).isEqualTo("NaN");
    assertThat(convert(Double.POSITIVE_INFINITY, PG_FLOAT8, ORA_VARCHAR)).isEqualTo("Infinity");
    assertThat(convert((double) 0.1f, PG_FLOAT4, ORA_VARCHAR)).isEqualTo("0.1");
    assertThat(convert("0.1", ORA_VARCHAR, PG_FLOAT8)).isEqualTo(0.1d);
    assertThat(convert("4.9E-324", ORA_VARCHAR, PG_FLOAT8)).isEqualTo(4.9E-324d);
    assertThat(convert("NaN", ORA_VARCHAR, PG_FLOAT8)).isEqualTo(Double.NaN);
    assertThat(convert("0.1", ORA_VARCHAR, PG_FLOAT4)).isEqualTo((double) 0.1f);
  }

  @Test
  void numericTextBecomesBinaryFloatingPointWhenItsShortestFormHasTheSameValue() {
    // Spec: README.md > Type conversions (Text -> Binary floating point)
    // Given / When / Then
    for (String text : new String[] {"0.10", "1e-1", ".1", "+0.1"}) {
      assertThat(convert(text, ORA_VARCHAR, PG_FLOAT8)).as(text).isEqualTo(0.1d);
    }
    assertThat(convert("1", ORA_VARCHAR, PG_FLOAT8)).isEqualTo(1.0d);
    assertThat(convert("-Infinity", ORA_VARCHAR, PG_FLOAT8)).isEqualTo(Double.NEGATIVE_INFINITY);
    // digits the double would round away, a value beyond its range, or not a number fail
    for (String text :
        new String[] {
          "0.10000000000000001", "1e400", "1e-400", " 0.1", "0x1p3", "1d", "abc", "", "nan", "inf"
        }) {
      assertInexact(text, ORA_VARCHAR, PG_FLOAT8);
    }
    assertInexact("16777217", ORA_VARCHAR, PG_FLOAT4);
  }

  @Test
  void dateAndTimeBecomeIsoTextWithoutTrailingFractionZeros() {
    // Spec: README.md > Type conversions (Date and time -> Text)
    // Given
    LocalDateTime midnight = LocalDateTime.of(2026, 11, 27, 0, 0);
    LocalDateTime withFraction = LocalDateTime.of(2026, 11, 27, 13, 45, 0, 123_000_000);
    // When / Then
    assertThat(convert(midnight, PG_DATE, ORA_VARCHAR)).isEqualTo("2026-11-27");
    assertThat(convert(midnight, ORA_DATE, PG_TEXT)).isEqualTo("2026-11-27 00:00:00");
    assertThat(convert(withFraction, pgTimestamp("timestamp", 6), ORA_VARCHAR))
        .isEqualTo("2026-11-27 13:45:00.123");
  }

  @Test
  void isoTextBecomesADateOrTimestamp() {
    // Spec: README.md > Type conversions (Text -> Date and time, also with an ISO T)
    // Given
    LocalDateTime expected = LocalDateTime.of(2026, 11, 27, 13, 45, 0, 123_000_000);
    // When / Then
    assertThat(convert("2026-11-27 13:45:00.123", PG_TEXT, ORA_TIMESTAMP)).isEqualTo(expected);
    assertThat(convert("2026-11-27T13:45:00.123", PG_TEXT, ORA_TIMESTAMP)).isEqualTo(expected);
    assertThat(convert("2026-11-27", ORA_VARCHAR, PG_DATE))
        .isEqualTo(LocalDateTime.of(2026, 11, 27, 0, 0));
  }

  @Test
  void temporalTextKeepsItsValueWhateverItsFractionZeros() {
    // Spec: README.md > Type conversions (Text -> Date and time, the value must fit)
    // Given / When / Then
    assertThat(convert("2026-11-27 00:00:00", PG_TEXT, PG_DATE))
        .isEqualTo(LocalDateTime.of(2026, 11, 27, 0, 0));
    assertThat(convert("2026-11-27 13:45:00.1200", PG_TEXT, pgTimestamp("timestamp", 6)))
        .isEqualTo(LocalDateTime.of(2026, 11, 27, 13, 45, 0, 120_000_000));
    assertThat(convert("2026-11-27T13:45:00.0", PG_TEXT, ORA_TIMESTAMP))
        .isEqualTo(LocalDateTime.of(2026, 11, 27, 13, 45));
    // a fraction finer than the target keeps fails
    assertInexact("2026-11-27 13:45:00.1234567", PG_TEXT, pgTimestamp("timestamp", 6));
  }

  @Test
  void aNumberBecomesBinaryFloatingPointWhenTheDoubleHoldsItsValue() {
    // Spec: README.md > Type conversions (Exact number -> Binary floating point)
    // Given 2^60, held exactly by a double, and 2^60 + 1, which is not
    BigDecimal twoToThe60 = new BigDecimal("1152921504606846976");
    // When / Then
    assertThat(convert(twoToThe60, pg("int8"), PG_FLOAT8)).isEqualTo(0x1p60);
    assertInexact(twoToThe60.add(BigDecimal.ONE), pg("int8"), PG_FLOAT8);
    assertInexact(new BigDecimal("16777217"), pg("int8"), PG_FLOAT4);
    assertThat(convert(new BigDecimal("1024"), pg("int8"), PG_FLOAT8)).isEqualTo(1024.0);
    assertThat(convert(new BigDecimal("0.5"), ORA_NUMBER, PG_FLOAT4)).isEqualTo(0.5);
  }

  @Test
  void dateTextInAnyOtherFormOrNotARealDateFails() {
    // Spec: README.md > Type conversions (anything else fails)
    // Given / When / Then
    for (String text :
        new String[] {
          "27/11/2026",
          "2026-02-30",
          "2026-11-27 24:00:00",
          "2026-11-27 13:45",
          "26-11-27",
          "2026-11-27 13:45:00.",
          "2026-11-27 13:45:00.1234567891",
          " 2026-11-27",
          "2026-11-27Z"
        }) {
      assertInexact(text, PG_TEXT, ORA_TIMESTAMP);
    }
    // a time of day does not fit a date
    assertInexact("2026-11-27 10:00:00", ORA_VARCHAR, PG_DATE);
  }

  @Test
  void aDateBecomesATimestampAtMidnightAndATimestampADateOnlyWithoutTime() {
    // Spec: README.md > Type conversions (Date <-> Timestamp)
    // Given
    LocalDateTime midnight = LocalDateTime.of(2026, 1, 31, 0, 0);
    LocalDateTime afternoon = LocalDateTime.of(2026, 1, 31, 15, 0);
    // When / Then
    assertThat(convert(midnight, PG_DATE, ORA_TIMESTAMP)).isEqualTo(midnight);
    assertThat(convert(midnight, ORA_DATE, PG_DATE)).isEqualTo(midnight);
    assertThat(convert(afternoon, ORA_DATE, pgTimestamp("timestamp", 6))).isEqualTo(afternoon);
    assertInexact(afternoon, ORA_DATE, PG_DATE);
  }

  @Test
  void conversionsIgnoreTheLocaleAndTimeZoneOfTheJvm() {
    // Spec: README.md > Type conversions (never depend on locale, time zone or session)
    // Given a JVM with a comma decimal separator and a time zone far from UTC
    Locale locale = Locale.getDefault();
    TimeZone zone = TimeZone.getDefault();
    try {
      Locale.setDefault(Locale.GERMANY);
      TimeZone.setDefault(TimeZone.getTimeZone("Pacific/Kiritimati"));
      // When / Then
      assertThat(convert(new BigDecimal("-1234.5"), ORA_NUMBER_10_2, PG_TEXT))
          .isEqualTo("-1234.50");
      assertThat(convert(0.5d, PG_FLOAT8, ORA_VARCHAR)).isEqualTo("0.5");
      assertThat(convert("2026-03-29 02:30:00", PG_TEXT, ORA_TIMESTAMP))
          .isEqualTo(LocalDateTime.of(2026, 3, 29, 2, 30));
      assertInexact("1,5", PG_TEXT, ORA_NUMBER);
    } finally {
      Locale.setDefault(locale);
      TimeZone.setDefault(zone);
    }
  }

  @Test
  void aTargetTextIsComparedAsAValueOfTheSourcesFamily() {
    // Spec: README.md > Comparing values (precedence: text compares as the other family)
    // Given / When / Then: the target already holds the value, in another notation
    assertThat(Values.matches(new BigDecimal("1.2"), ORA_NUMBER, "1.20", PG_TEXT)).isTrue();
    assertThat(Values.matches(new BigDecimal("1000"), ORA_NUMBER, "1e3", PG_TEXT)).isTrue();
    assertThat(Values.matches(0.1d, PG_FLOAT8, "0.10", ORA_VARCHAR)).isTrue();
    LocalDateTime midnight = LocalDateTime.of(2026, 11, 27, 0, 0);
    assertThat(Values.matches(midnight, PG_DATE, "2026-11-27T00:00:00", ORA_VARCHAR)).isTrue();
    // a text source compares as the target's family
    assertThat(Values.matches("1.20", PG_TEXT, new BigDecimal("1.2"), ORA_NUMBER)).isTrue();
    // another value, a text that is not a number, or NULL against a value, do not match
    assertThat(Values.matches(new BigDecimal("1.2"), ORA_NUMBER, "1.21", PG_TEXT)).isFalse();
    assertThat(Values.matches(new BigDecimal("1.2"), ORA_NUMBER, "abc", PG_TEXT)).isFalse();
    assertThat(Values.matches(new BigDecimal("1.2"), ORA_NUMBER, null, PG_TEXT)).isFalse();
    assertThat(Values.matches(null, ORA_NUMBER, null, PG_TEXT)).isTrue();
    // a source value the target cannot hold fails instead of comparing
    assertThatThrownBy(() -> Values.matches("abc", PG_TEXT, BigDecimal.ONE, ORA_NUMBER))
        .isInstanceOf(ValueException.class);
  }

  @Test
  void pairsThatNeedInformationTheColumnsDoNotCarryFailValidation() {
    // Spec: README.md > Type conversions (not converted automatically)
    // Given / When / Then
    assertThat(TypeConversions.unsupported(pgTimestamp("timestamptz", 6), ORA_TIMESTAMP))
        .hasValueSatisfying(reason -> assertThat(reason).contains("time zone"));
    assertThat(TypeConversions.unsupported(ORA_TIMESTAMP, pgTimestamp("timestamptz", 6)))
        .isPresent();
    assertThat(TypeConversions.unsupported(ORA_VARCHAR, PG_BOOL))
        .hasValueSatisfying(reason -> assertThat(reason).contains("boolean"));
    assertThat(TypeConversions.unsupported(PG_BOOL, ORA_VARCHAR)).isPresent();
    assertThat(TypeConversions.unsupported(pg("bytea"), ORA_VARCHAR))
        .hasValueSatisfying(reason -> assertThat(reason).contains("encoding"));
    assertThat(TypeConversions.unsupported(ORA_VARCHAR, pg("bytea"))).isPresent();
    assertThat(TypeConversions.unsupported(ora("CLOB"), ORA_NUMBER))
        .hasValueSatisfying(reason -> assertThat(reason).contains("LOB"));
    assertThat(TypeConversions.unsupported(ORA_NUMBER, ora("CLOB"))).isPresent();
    assertThat(TypeConversions.unsupported(PG_BOOL, PG_FLOAT8)).isPresent();
    assertThat(TypeConversions.unsupported(ORA_DATE, ORA_NUMBER)).isPresent();
  }

  @Test
  void pairsOfTheMatrixAndOfOneFamilyPassValidationInBothDirections() {
    // Spec: README.md > Type conversions (matrix), Comparing values (same family)
    // Given
    ColumnType[][] pairs = {
      {PG_BOOL, ORA_NUMBER_1},
      {ORA_NUMBER, PG_FLOAT8},
      {ORA_NUMBER, PG_TEXT},
      {PG_FLOAT8, ORA_VARCHAR},
      {ORA_DATE, PG_TEXT},
      {PG_DATE, ORA_TIMESTAMP},
      {ora("CLOB"), PG_TEXT},
      {ora("BLOB"), pg("bytea")},
      {ora("BINARY_DOUBLE"), PG_FLOAT4},
    };
    // When / Then
    for (ColumnType[] pair : pairs) {
      assertThat(TypeConversions.unsupported(pair[0], pair[1])).isEmpty();
      assertThat(TypeConversions.unsupported(pair[1], pair[0])).isEmpty();
    }
  }

  @Test
  void engineSpecificTypesGoOnlyIntoTheSameTypeOfTheSameEngine() {
    // Spec: README.md > Type conversions (engine-specific types within one engine)
    // Given
    ColumnType json = pg("json");
    ColumnType jsonb = pg("jsonb");
    ColumnType interval = ora("INTERVAL DAY(2) TO SECOND(6)");
    // When / Then
    assertThat(TypeConversions.unsupported(json, pg("json"))).isEmpty();
    assertThat(TypeConversions.unsupported(json, jsonb)).isPresent();
    assertThat(TypeConversions.unsupported(json, ora("CLOB"))).isPresent();
    assertThat(TypeConversions.unsupported(pg("interval"), interval)).isPresent();
    assertThat(TypeConversions.unsupported(interval, interval)).isEmpty();
    assertThat(convert("{\"a\": 1}", json, pg("json"))).isEqualTo("{\"a\": 1}");
  }

  @Test
  void keyColumnsAreNeverConverted() {
    // Spec: README.md > Key order (keys never converted), Validation
    // Given / When / Then
    assertThat(TypeConversions.keyMismatch(ORA_NUMBER, PG_TEXT))
        .hasValueSatisfying(reason -> assertThat(reason).contains("never converted"));
    assertThat(TypeConversions.keyMismatch(ORA_DATE, PG_TEXT)).isPresent();
    assertThat(TypeConversions.keyMismatch(ORA_NUMBER, pgNumeric(10, 0))).isEmpty();
    assertThat(TypeConversions.keyMismatch(ORA_DATE, PG_DATE)).isEmpty();
  }

  @Test
  void aFailedConversionNamesTheReasonButNeverTheValue() {
    // Spec: AGENTS.md > Security and data; README.md > Comparing values (never the value)
    // Given
    String secret = "4111111111111111.5";
    // When / Then
    assertThatThrownBy(() -> convert(secret, PG_TEXT, ora("NUMBER", 20, 0)))
        .isInstanceOf(ValueException.class)
        .hasMessageNotContaining("4111")
        .satisfies(
            e ->
                assertThat(((ValueException) e).at("CARD", "PAN", 7, "source").getMessage())
                    .contains("'CARD'", "'PAN'", "row 7", "source")
                    .doesNotContain("4111"));
    assertThatThrownBy(() -> convert("01-555", PG_TEXT, ORA_NUMBER)).hasMessageNotContaining("555");
  }
}
