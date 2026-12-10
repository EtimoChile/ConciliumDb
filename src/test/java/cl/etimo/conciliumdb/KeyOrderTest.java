package cl.etimo.conciliumdb;

import static cl.etimo.conciliumdb.Columns.oracle;
import static cl.etimo.conciliumdb.Columns.oracleIn;
import static cl.etimo.conciliumdb.Columns.postgresql;
import static cl.etimo.conciliumdb.Columns.postgresqlIn;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Contract: README.md > "Key order" (DEC-006), the canonical order both engines share. */
class KeyOrderTest {

  private static List<Object> key(Object... values) {
    return Arrays.asList(values);
  }

  @Test
  void textKeysSortByUnicodeCodePointNotByUtf16Unit() {
    // Spec: README.md > Key order (text by Unicode code point)
    // Given U+FF5E (one UTF-16 unit) and U+1F600 (a surrogate pair, D83D ...)
    String fullwidthTilde = "～";
    String emoji = "😀";
    // When / Then: code points put the emoji last, UTF-16 units would put it first
    assertThat(KeyOrder.CODE_POINTS.compare(fullwidthTilde, emoji)).isNegative();
    assertThat(fullwidthTilde.compareTo(emoji)).isPositive();
    assertThat(KeyOrder.CODE_POINTS.compare("B", "a")).isNegative();
    assertThat(KeyOrder.CODE_POINTS.compare("a", "ab")).isNegative();
    assertThat(KeyOrder.CODE_POINTS.compare("é", "f")).isPositive();
  }

  @Test
  void nullSortsBeforeEveryValue() {
    // Spec: README.md > Key order (NULL first)
    // Given
    KeyOrder order = new KeyOrder(List.of(KeyOrder.NUMBERS, KeyOrder.CODE_POINTS));
    // When / Then
    assertThat(order.compare(key(null, "a"), key(BigDecimal.ONE.negate(), "a"))).isNegative();
    assertThat(order.compare(key(BigDecimal.ONE, null), key(BigDecimal.ONE, ""))).isNegative();
    assertThat(order.compare(key(null, null), key(null, null))).isZero();
  }

  @Test
  void numbersSortByValueAndBinaryByUnsignedBytes() {
    // Spec: README.md > Key order (numbers by value, binary by unsigned bytes)
    // Given / When / Then
    assertThat(KeyOrder.NUMBERS.compare(new BigDecimal("1.00"), BigDecimal.ONE)).isZero();
    assertThat(KeyOrder.NUMBERS.compare(new BigDecimal("-10"), new BigDecimal("-9"))).isNegative();
    assertThat(KeyOrder.BYTES.compare(new byte[] {0x7f}, new byte[] {(byte) 0x80})).isNegative();
    assertThat(KeyOrder.BYTES.compare(new byte[] {1}, new byte[] {1, 0})).isNegative();
  }

  @Test
  void oracleCharIsBlankPaddedAndPostgresqlCharIgnoresTrailingBlanks() {
    // Spec: README.md > Key order (fixed-length text)
    // Given / When / Then
    assertThat(KeyOrder.BLANK_PADDED.compare("a", "a  ")).isZero();
    // padded with blanks, 'a' sorts after 'a\t' (U+0020 > U+0009)
    assertThat(KeyOrder.BLANK_PADDED.compare("a", "a\t")).isPositive();
    assertThat(KeyOrder.TRAILING_BLANKS_IGNORED.compare("a", "a  ")).isZero();
    assertThat(KeyOrder.TRAILING_BLANKS_IGNORED.compare("a", "a\t")).isNegative();
    assertThat(new OracleEngine().keyComparator(oracle("CHAR", 10, null, null).type()))
        .isSameAs(KeyOrder.BLANK_PADDED);
    assertThat(
            new PostgresqlEngine().keyComparator(postgresql("character(10)", "bpchar", 14).type()))
        .isSameAs(KeyOrder.TRAILING_BLANKS_IGNORED);
  }

  @Test
  void theCheckerAcceptsAscendingKeysAndFailsOnAnInversionWithoutTheKey() {
    // Spec: README.md > How the merge works (both streams are checked as read)
    // Given
    KeyOrder.Checker checker =
        new KeyOrder(List.of(KeyOrder.CODE_POINTS)).checker("CUSTOMER", "target", true);
    checker.next(key((Object) null));
    checker.next(key("alice"));
    checker.next(key("bob"));
    // When / Then
    assertThatThrownBy(() -> checker.next(key("anna")))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("'CUSTOMER'")
        .hasMessageContaining("target")
        .hasMessageContaining("row 4")
        .hasMessageNotContaining("anna")
        .hasMessageNotContaining("bob");
  }

  @Test
  void aRepeatedKeyFailsOnlyWhenTheKeyIsUnique() {
    // Spec: README.md > How the merge works (duplicate keys)
    // Given
    KeyOrder order = new KeyOrder(List.of(KeyOrder.NUMBERS));
    KeyOrder.Checker unique = order.checker("T", "source", true);
    KeyOrder.Checker declared = order.checker("T", "source", false);
    // When
    unique.next(key(BigDecimal.ONE));
    declared.next(key(BigDecimal.ONE));
    declared.next(key(new BigDecimal("1.0")));
    // Then
    assertThatThrownBy(() -> unique.next(key(new BigDecimal("1.00"))))
        .hasMessageContaining("rows 1 and 2")
        .hasMessageNotContaining("1.00");
  }

  @Test
  void keyColumnTypesOutsideTheKeyTableAreRejected() {
    // Spec: README.md > Key order (supported key types)
    // Given / When / Then
    for (String type : new String[] {"BINARY_DOUBLE", "BINARY_FLOAT", "BOOLEAN", "CLOB", "BLOB"}) {
      assertThat(oracle(type, 8, null, null).keyUnsupported()).as(type).isNotNull();
    }
    assertThat(oracle("INTERVAL DAY(2) TO SECOND(6)", 11, null, null).keyUnsupported()).isNotNull();
    for (String type : new String[] {"float8", "float4", "bool", "uuid", "jsonb", "interval"}) {
      assertThat(postgresql(type, type, -1).keyUnsupported()).as(type).isNotNull();
    }
  }

  @Test
  void textKeysNeedACodePointOrderedCharacterSetAndOracleNeedsThemShort() {
    // Spec: README.md > Key order (text keys)
    // Given / When / Then
    assertThat(oracle("VARCHAR2", 2000, null, null).keyUnsupported()).isNull();
    assertThat(oracle("VARCHAR2", 2001, null, null).keyUnsupported()).contains("NLSSORT");
    assertThat(oracleIn("WE8MSWIN1252", "VARCHAR2", 10, null, null).keyUnsupported())
        .contains("AL32UTF8");
    assertThat(oracle("NVARCHAR2", 20, null, null).keyUnsupported()).isNotNull();
    assertThat(oracle("NCHAR", 20, null, null).keyUnsupported()).isNotNull();
    assertThat(postgresql("text", "text", -1).keyUnsupported()).isNull();
    assertThat(postgresqlIn("LATIN1", "text", "text", -1).keyUnsupported()).contains("UTF8");
  }

  @Test
  void supportedKeyTypesAreAcceptedOnBothEngines() {
    // Spec: README.md > Key order (supported key types)
    // Given / When / Then
    assertThat(oracle("NUMBER", 22, 10, 0).keyUnsupported()).isNull();
    assertThat(oracle("DATE", 7, null, null).keyUnsupported()).isNull();
    assertThat(oracle("TIMESTAMP(6) WITH TIME ZONE", 13, null, 6).keyUnsupported()).isNull();
    assertThat(oracle("RAW", 16, null, null).keyUnsupported()).isNull();
    assertThat(oracle("CHAR", 10, null, null).keyUnsupported()).isNull();
    for (String type : new String[] {"int4", "int8", "numeric", "date", "timestamptz", "bytea"}) {
      assertThat(postgresql(type, type, -1).keyUnsupported()).as(type).isNull();
    }
  }

  @Test
  void bothEnginesShareOneComparatorPerKeyFamily() {
    // Spec: README.md > Key order (one canonical order on both engines)
    // Given values sorted by Oracle's comparator for VARCHAR2
    List<Object> values = new ArrayList<>(List.of("b", "a", "😀", "～", "A", "ab", "é"));
    Comparator<Object> oracle =
        new OracleEngine().keyComparator(oracle("VARCHAR2", 10, null, null).type());
    Comparator<Object> postgresql =
        new PostgresqlEngine().keyComparator(postgresql("text", "text", -1).type());
    // When
    List<Object> byOracle = new ArrayList<>(values);
    byOracle.sort(oracle);
    List<Object> byPostgresql = new ArrayList<>(values);
    byPostgresql.sort(postgresql);
    // Then
    assertThat(byOracle).containsExactlyElementsOf(byPostgresql);
    assertThat(byOracle).containsExactly("A", "a", "ab", "b", "é", "～", "😀");
  }
}
