package cl.etimo.conciliumdb.integration.cross;

import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.column;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.read;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.stored;
import static cl.etimo.conciliumdb.integration.cross.CrossDatabases.write;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ColumnConversion;
import cl.etimo.conciliumdb.core.ColumnConversion.BooleanText;
import cl.etimo.conciliumdb.core.ColumnConversion.Encoding;
import cl.etimo.conciliumdb.core.ColumnConversion.TimeZone;
import cl.etimo.conciliumdb.core.ValueException;
import cl.etimo.conciliumdb.core.Values;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Column;
import cl.etimo.conciliumdb.integration.cross.CrossDatabases.Database;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Contract: README.md > "Declared conversions" across engines, in both directions, through real
 * columns of Oracle and PostgreSQL. Opt-in: {@code mvn test -Pcross-engine-integration} (needs
 * Docker).
 */
@Tag("cross_engine_integration")
class CrossDeclaredConversionTest {

  private static final LocalDateTime LOCAL = LocalDateTime.of(2026, 1, 15, 12, 0, 0, 123_456_000);
  private static final Instant INSTANT = Instant.parse("2026-01-15T15:00:00.123456Z");
  private static final ColumnConversion SANTIAGO = new TimeZone(ZoneId.of("America/Santiago"));
  private static final byte[] BYTES = {0, (byte) 0xFF, 0x10};

  private static Database oracle;
  private static Database postgresql;

  @BeforeAll
  static void start() throws SQLException {
    oracle = CrossDatabases.oracle();
    postgresql = CrossDatabases.postgresql();
  }

  /**
   * Checks that {@code values} reach {@code target} as {@code expected} and that the merge then
   * finds nothing to update.
   */
  private static void assertDeclared(
      ColumnConversion declared,
      Column source,
      Column target,
      List<Object> values,
      List<Object> expected)
      throws SQLException {
    write(source, values);
    List<Object> sources = read(source);
    List<Object> converted = new ArrayList<>();
    for (Object value : sources) {
      converted.add(Values.toTarget(value, source.type(), target.type(), declared));
    }
    write(target, converted);
    List<Object> targets = read(target);
    assertThat(targets).hasSize(expected.size());
    for (int i = 0; i < expected.size(); i++) {
      String what = source + " -> " + target + ", row " + i;
      assertThat(Values.equal(expected.get(i), Values.stored(targets.get(i), target.type())))
          .as("%s: the target reads back the specified value", what)
          .isTrue();
      assertThat(
              Values.matches(
                  sources.get(i), source.type(), targets.get(i), target.type(), declared))
          .as("%s: the target holds the source value", what)
          .isTrue();
    }
  }

  @Test
  void textBooleansFollowTheDeclaredMap() throws SQLException {
    // Spec: README.md > Declared conversions (boolean)
    // Given / When / Then
    ColumnConversion map = new BooleanText("SI", "NO");
    assertDeclared(
        map,
        column(oracle, "CHAR(3 CHAR)"),
        column(postgresql, "boolean"),
        List.of("SI", "NO"),
        List.of(true, false));
    assertDeclared(
        map,
        column(postgresql, "boolean"),
        column(oracle, "CHAR(3 CHAR)"),
        List.of(true, false),
        List.of("SI", "NO"));
    assertDeclared(
        map,
        column(oracle, "BOOLEAN"),
        column(postgresql, "text"),
        List.of(true, false),
        List.of("SI", "NO"));
  }

  @Test
  void localTimesAreReadAndWrittenInTheDeclaredZone() throws SQLException {
    // Spec: README.md > Declared conversions (timeZone)
    // Given / When / Then
    assertDeclared(
        SANTIAGO,
        column(oracle, "TIMESTAMP(6)"),
        column(postgresql, "timestamptz"),
        List.of(LOCAL),
        List.of(INSTANT));
    assertDeclared(
        SANTIAGO,
        column(postgresql, "timestamptz"),
        column(oracle, "TIMESTAMP(6)"),
        List.of(INSTANT),
        List.of(LOCAL));
    assertDeclared(
        SANTIAGO,
        column(oracle, "TIMESTAMP(6) WITH TIME ZONE"),
        column(postgresql, "timestamp(6)"),
        List.of(INSTANT),
        List.of(LOCAL));
    assertDeclared(
        SANTIAGO,
        column(postgresql, "timestamp(6)"),
        column(oracle, "TIMESTAMP(6) WITH TIME ZONE"),
        List.of(LOCAL),
        List.of(INSTANT));
  }

  @Test
  void anInfiniteTimestampIsNotConverted() throws SQLException {
    // Spec: README.md > Declared conversions (infinite timestamps fail)
    // Given
    for (String type : List.of("timestamp(6)", "timestamptz")) {
      Column source = column(postgresql, type);
      Column target =
          column(
              oracle, type.equals("timestamptz") ? "TIMESTAMP(6)" : "TIMESTAMP(6) WITH TIME ZONE");
      try (Statement statement = postgresql.connection().createStatement()) {
        statement.execute(
            "INSERT INTO "
                + ReadQuery.quote(source.table())
                + " VALUES (0, 'infinity'), (1, '-infinity')");
      }
      // When / Then
      for (Object value : read(source)) {
        assertThatThrownBy(() -> Values.toTarget(value, source.type(), target.type(), SANTIAGO))
            .isInstanceOf(ValueException.class)
            .hasMessageContaining("infinite");
      }
    }
  }

  @Test
  void binaryAndTextFollowTheDeclaredEncoding() throws SQLException {
    // Spec: README.md > Declared conversions (encoding)
    // Given / When / Then
    assertDeclared(
        Encoding.HEX,
        column(oracle, "RAW(10)"),
        column(postgresql, "text"),
        List.of(BYTES),
        List.of("00FF10"));
    assertDeclared(
        Encoding.BASE64,
        column(postgresql, "bytea"),
        column(oracle, "VARCHAR2(20 CHAR)"),
        List.of(BYTES),
        List.of("AP8Q"));
    assertDeclared(
        Encoding.UTF_8,
        column(postgresql, "text"),
        column(oracle, "RAW(10)"),
        List.of("ñ"),
        List.of(new byte[] {(byte) 0xC3, (byte) 0xB1}));
    assertDeclared(
        Encoding.HEX,
        column(oracle, "VARCHAR2(20 CHAR)"),
        column(postgresql, "bytea"),
        List.of("00ff10"),
        List.of(BYTES));
    Column raw = column(oracle, "RAW(10)");
    Column text = column(postgresql, "text");
    Object invalid = stored(raw, (Object) new byte[] {(byte) 0xC3, 0x28}).getFirst();
    assertThatThrownBy(() -> Values.toTarget(invalid, raw.type(), text.type(), Encoding.UTF_8))
        .isInstanceOf(ValueException.class);
    Object blank = stored(raw, (Object) new byte[] {0x41, 0x20}).getFirst();
    for (Database database : List.of(oracle, postgresql)) {
      Column padded = column(database, database == oracle ? "CHAR(5 CHAR)" : "char(5)");
      assertThatThrownBy(() -> Values.toTarget(blank, raw.type(), padded.type(), Encoding.UTF_8))
          .isInstanceOf(ValueException.class)
          .hasMessageContaining("blank");
    }
  }
}
