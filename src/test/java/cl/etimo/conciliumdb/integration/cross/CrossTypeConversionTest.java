package cl.etimo.conciliumdb.integration.cross;

import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.assertCarried;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.assertRefused;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.column;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.stored;
import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.core.Values;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Column;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Database;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Transfer;
import java.math.BigDecimal;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Contract: README.md > "Type conversions" across engines: each pair of the conversion matrix, in
 * both directions, through real columns of Oracle and PostgreSQL: the value is written in the
 * target's standard form and read back as converted, a value that would lose information fails, and
 * a target text is compared as a value of the source's family. Opt-in: {@code mvn test
 * -Pcross-engine-integration} (needs Docker).
 */
@Tag("cross_engine_integration")
class CrossTypeConversionTest {

  private static final LocalDateTime MIDNIGHT = LocalDateTime.of(2026, 11, 27, 0, 0);
  private static final LocalDateTime SECONDS = LocalDateTime.of(2026, 11, 27, 13, 45, 7);

  private static Database oracle;
  private static Database postgresql;

  @BeforeAll
  static void start() throws SQLException {
    oracle = CrossDatabases.oracle();
    postgresql = CrossDatabases.postgresql();
  }

  /** Checks that {@code values} reach {@code target} as {@code converted}, in order. */
  private static void assertConverted(
      Column source, Column target, List<Object> values, List<Object> converted)
      throws SQLException {
    Transfer transfer = assertCarried(source, target, values.toArray());
    for (int i = 0; i < converted.size(); i++) {
      Object stored = Values.stored(transfer.target().get(i), target.type());
      assertThat(Values.equal(converted.get(i), stored))
          .as(
              "%s -> %s: %s becomes %s, not %s",
              source, target, values.get(i), converted.get(i), stored)
          .isTrue();
    }
  }

  private static BigDecimal number(String text) {
    return new BigDecimal(text);
  }

  @Test
  void booleansBecomeOneOrZeroAndBack() throws SQLException {
    // Spec: README.md > Type conversions (Boolean <-> Exact number)
    // Given / When / Then
    assertConverted(
        column(postgresql, "boolean"),
        column(oracle, "NUMBER(1)"),
        List.of(true, false),
        List.of(BigDecimal.ONE, BigDecimal.ZERO));
    assertConverted(
        column(oracle, "NUMBER(1)"),
        column(postgresql, "boolean"),
        List.of(BigDecimal.ONE, BigDecimal.ZERO),
        List.of(true, false));
    assertConverted(
        column(oracle, "BOOLEAN"),
        column(postgresql, "smallint"),
        List.of(true, false),
        List.of(BigDecimal.ONE, BigDecimal.ZERO));
    assertConverted(
        column(postgresql, "smallint"),
        column(oracle, "BOOLEAN"),
        List.of(BigDecimal.ONE, BigDecimal.ZERO),
        List.of(true, false));
    assertRefused(column(oracle, "NUMBER(1)"), column(postgresql, "boolean"), number("2"));
  }

  @Test
  void exactNumbersAndBinaryFloatingPointConvertOnlyWithoutLoss() throws SQLException {
    // Spec: README.md > Type conversions (Exact number <-> Binary floating point)
    // Given / When / Then
    assertConverted(
        column(oracle, "NUMBER"),
        column(postgresql, "float8"),
        List.of(number("0.5"), number("1152921504606846976")),
        List.of(0.5d, 0x1p60));
    assertRefused(column(oracle, "NUMBER"), column(postgresql, "float8"), number("0.1"));
    assertConverted(
        column(postgresql, "numeric"),
        column(oracle, "BINARY_FLOAT"),
        List.of(number("-2.5")),
        List.of(-2.5d));
    assertRefused(
        column(postgresql, "numeric"), column(oracle, "BINARY_FLOAT"), number("16777217"));
    assertConverted(
        column(postgresql, "float8"),
        column(oracle, "NUMBER"),
        List.of(0.1d, -1.5e-7d, 1e100d),
        List.of(number("0.1"), number("-1.5E-7"), number("1E+100")));
    assertRefused(column(postgresql, "float8"), column(oracle, "NUMBER"), Double.NaN, -0.0d);
    assertConverted(
        column(oracle, "BINARY_DOUBLE"),
        column(postgresql, "numeric(10,2)"),
        List.of(0.1d, 12.5d),
        List.of(number("0.1"), number("12.5")));
    assertRefused(
        column(oracle, "BINARY_DOUBLE"),
        column(postgresql, "numeric(10,2)"),
        0.125d,
        Double.POSITIVE_INFINITY);
  }

  @Test
  void numbersBecomePlainTextWithTheSourceScale() throws SQLException {
    // Spec: README.md > Type conversions (Exact number -> Text)
    // Given / When / Then
    assertConverted(
        column(oracle, "NUMBER(10,2)"),
        column(postgresql, "text"),
        List.of(number("1.5"), number("-1234.5"), BigDecimal.ZERO),
        List.of("1.50", "-1234.50", "0.00"));
    assertConverted(
        column(oracle, "NUMBER"),
        column(postgresql, "varchar(40)"),
        List.of(number("1E+3"), number("0.00000001")),
        List.of("1000", "0.00000001"));
    assertConverted(
        column(postgresql, "numeric(10,2)"),
        column(oracle, "VARCHAR2(20 CHAR)"),
        List.of(number("1.5")),
        List.of("1.50"));
  }

  @Test
  void numericTextBecomesTheTargetsNumberInAnyNotation() throws SQLException {
    // Spec: README.md > Type conversions (Text -> Exact number)
    // Given / When / Then
    assertConverted(
        column(postgresql, "text"),
        column(oracle, "NUMBER(10,1)"),
        List.of("1.20", "+01", "1e3", ".5", "-0"),
        List.of(number("1.2"), BigDecimal.ONE, number("1000"), number("0.5"), BigDecimal.ZERO));
    assertConverted(
        column(oracle, "VARCHAR2(20 CHAR)"),
        column(postgresql, "numeric(10,2)"),
        List.of("-0.5", "12345678.90"),
        List.of(number("-0.5"), number("12345678.9")));
    assertRefused(
        column(postgresql, "text"), column(oracle, "NUMBER(10,1)"), "abc", "1.25", "1,5", " 1");
    assertRefused(
        column(oracle, "VARCHAR2(20 CHAR)"), column(postgresql, "numeric(5,2)"), "1000", "1e");
  }

  @Test
  void binaryFloatingPointAndTextConvertThroughTheShortestForm() throws SQLException {
    // Spec: README.md > Type conversions (Binary floating point <-> Text)
    // Given / When / Then
    assertConverted(
        column(postgresql, "float8"),
        column(oracle, "VARCHAR2(30 CHAR)"),
        List.of(0.1d, Double.NaN, 4.9e-324d, Double.NEGATIVE_INFINITY),
        List.of("0.1", "NaN", "4.9E-324", "-Infinity"));
    assertConverted(
        column(oracle, "BINARY_FLOAT"),
        column(postgresql, "text"),
        List.of((double) 0.1f),
        List.of("0.1"));
    assertConverted(
        column(oracle, "VARCHAR2(30 CHAR)"),
        column(postgresql, "float8"),
        List.of("0.10", "-Infinity", "1e-1"),
        List.of(0.1d, Double.NEGATIVE_INFINITY, 0.1d));
    assertConverted(
        column(postgresql, "text"),
        column(oracle, "BINARY_DOUBLE"),
        List.of("NaN"),
        List.of(Double.NaN));
    assertRefused(
        column(oracle, "VARCHAR2(30 CHAR)"),
        column(postgresql, "float8"),
        "0.10000000000000001",
        "1e400",
        "nan");
  }

  @Test
  void datesAndTimestampsBecomeIsoTextAndBack() throws SQLException {
    // Spec: README.md > Type conversions (Date and time <-> Text)
    // Given / When / Then
    assertConverted(
        column(oracle, "DATE"),
        column(postgresql, "text"),
        List.of(SECONDS, MIDNIGHT),
        List.of("2026-11-27 13:45:07", "2026-11-27 00:00:00"));
    assertConverted(
        column(postgresql, "date"),
        column(oracle, "VARCHAR2(30 CHAR)"),
        List.of(MIDNIGHT),
        List.of("2026-11-27"));
    assertConverted(
        column(postgresql, "timestamp(6)"),
        column(oracle, "VARCHAR2(30 CHAR)"),
        List.of(LocalDateTime.of(2026, 11, 27, 13, 45, 0, 120_000_000)),
        List.of("2026-11-27 13:45:00.12"));
    assertConverted(
        column(postgresql, "text"),
        column(oracle, "DATE"),
        List.of("2026-11-27T13:45:07", "2026-11-27"),
        List.of(SECONDS, MIDNIGHT));
    assertConverted(
        column(oracle, "VARCHAR2(30 CHAR)"),
        column(postgresql, "date"),
        List.of("2026-11-27 00:00:00", "2026-11-27"),
        List.of(MIDNIGHT, MIDNIGHT));
    assertRefused(
        column(oracle, "VARCHAR2(30 CHAR)"),
        column(postgresql, "date"),
        "2026-11-27 10:00:00",
        "2026-02-30",
        "27/11/2026");
    assertRefused(
        column(postgresql, "text"),
        column(oracle, "TIMESTAMP(3)"),
        "2026-11-27 13:45:00.1234",
        "2026-11-27 24:00:00");
  }

  @Test
  void aDateBecomesATimestampAtMidnightAndATimestampADateOnlyAtMidnight() throws SQLException {
    // Spec: README.md > Type conversions (Date <-> Timestamp)
    // Given / When / Then
    assertConverted(
        column(postgresql, "date"),
        column(oracle, "TIMESTAMP(6)"),
        List.of(MIDNIGHT),
        List.of(MIDNIGHT));
    assertConverted(
        column(oracle, "TIMESTAMP(6)"),
        column(postgresql, "date"),
        List.of(MIDNIGHT),
        List.of(MIDNIGHT));
    assertConverted(
        column(oracle, "DATE"), column(postgresql, "date"), List.of(MIDNIGHT), List.of(MIDNIGHT));
    assertRefused(column(oracle, "TIMESTAMP(6)"), column(postgresql, "date"), SECONDS);
    assertRefused(column(oracle, "DATE"), column(postgresql, "date"), SECONDS);
  }

  @Test
  void aTargetTextAlreadyHoldingTheValueInAnotherNotationNeedsNoUpdate() throws SQLException {
    // Spec: README.md > Comparing values (when one side is text, compare in the other family)
    // Given texts already stored in the target, as another program wrote them
    Column oracleNumber = column(oracle, "NUMBER");
    Column postgresqlText = column(postgresql, "text");
    Object source = stored(oracleNumber, number("1.2")).getFirst();
    List<Object> targets = stored(postgresqlText, "1.20", "1.2", "+1.2e0", "1.21", "abc", null);
    // When / Then
    assertThat(targets)
        .extracting(
            target -> Values.matches(source, oracleNumber.type(), target, postgresqlText.type()))
        .containsExactly(true, true, true, false, false, false);
    Column postgresqlFloat = column(postgresql, "float8");
    Column oracleText = column(oracle, "VARCHAR2(30 CHAR)");
    Object tenth = stored(postgresqlFloat, 0.1d).getFirst();
    assertThat(
            Values.matches(
                tenth,
                postgresqlFloat.type(),
                stored(oracleText, "0.10").getFirst(),
                oracleText.type()))
        .isTrue();
    Column oracleDate = column(oracle, "DATE");
    Object midnight = stored(oracleDate, MIDNIGHT).getFirst();
    assertThat(
            Values.matches(
                midnight,
                oracleDate.type(),
                stored(postgresqlText, "2026-11-27T00:00:00").getFirst(),
                postgresqlText.type()))
        .isTrue();
    // and a text source against a number target compares as numbers
    Column postgresqlNumeric = column(postgresql, "numeric(10,2)");
    assertThat(
            Values.matches(
                stored(oracleText, "1e3").getFirst(),
                oracleText.type(),
                stored(postgresqlNumeric, number("1000.00")).getFirst(),
                postgresqlNumeric.type()))
        .isTrue();
  }
}
