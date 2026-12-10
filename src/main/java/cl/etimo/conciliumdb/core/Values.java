package cl.etimo.conciliumdb.core;

import java.math.BigDecimal;
import java.nio.charset.Charset;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;

/**
 * The canonical value model (README.md > "Comparing values", DEC-007): a value as a column would
 * store it, and equality between two such values. Values are the Java objects of {@link
 * TypeFamily}; {@code null} is SQL {@code NULL}.
 */
public final class Values {

  private Values() {}

  /**
   * The source value {@code value}, read from a column of type {@code source}, as a column of type
   * {@code target} would store it: converted first, one way, into the target's standard form when
   * the families differ (DEC-020), then held to the target's storage rules ({@link #stored}).
   *
   * @throws ValueException when the value is not a value of the target's family (a text that is not
   *     a number, into a number) or the target would alter it
   */
  public static Object toTarget(Object value, ColumnType source, ColumnType target) {
    return toTarget(value, source, target, null);
  }

  /**
   * Like {@link #toTarget(Object, ColumnType, ColumnType)}, converting by the column's declared
   * conversion when {@code declared} is not {@code null} (DEC-027).
   */
  public static Object toTarget(
      Object value, ColumnType source, ColumnType target, ColumnConversion declared) {
    if (value == null) {
      return null;
    }
    // a LOB goes on as it is only into a LOB; any other column holds the whole value
    if (value instanceof Lob lob && !target.lob()) {
      value = Lobs.materialize(lob);
    }
    if (declared != null) {
      return stored(declared.convert(value, source, target), target);
    }
    if (source.family() == target.family()) {
      return stored(value, target);
    }
    return stored(TypeConversions.convert(value, source, target), target);
  }

  /**
   * Whether the target value {@code targetValue}, read from a column of type {@code target},
   * already holds the source value {@code sourceValue}, read from a column of type {@code source},
   * so that no update is needed. When the families differ and one side is text, they are compared
   * in the other side's family, as Oracle compares a {@code NUMBER} with a {@code VARCHAR2}
   * (DEC-020): a target text {@code 1.20} holds the source number {@code 1.2}, and a target text
   * that is not a value of the source's family holds no source value.
   *
   * @throws ValueException when the source value cannot be written into the target ({@link
   *     #toTarget})
   */
  public static boolean matches(
      Object sourceValue, ColumnType source, Object targetValue, ColumnType target) {
    return matches(sourceValue, source, targetValue, target, null);
  }

  /**
   * Like {@link #matches(Object, ColumnType, Object, ColumnType)} for a column with the declared
   * conversion {@code declared}, or none when {@code null}. A target text holds a source binary
   * value when it decodes to it (hexadecimal in either case).
   */
  public static boolean matches(
      Object sourceValue,
      ColumnType source,
      Object targetValue,
      ColumnType target,
      ColumnConversion declared) {
    Object expected = toTarget(sourceValue, source, target, declared);
    Object actual = stored(targetValue, target);
    if (expected == null
        || actual == null
        || source.family() == target.family()
        || target.family() != TypeFamily.TEXT
        || declared instanceof ColumnConversion.BooleanText) {
      return equal(expected, actual);
    }
    Object read;
    try {
      read =
          declared instanceof ColumnConversion.Encoding encoding
              ? encoding.bytes((String) actual)
              : TypeConversions.fromText((String) actual, source);
    } catch (ValueException e) {
      return false;
    }
    return equal(sourceValue, read);
  }

  /**
   * {@code value}, of the family of {@code type}, as a column of that type stores it, in the form
   * used to compare it: an Oracle {@code ''} is {@code NULL} and the trailing blanks of a {@code
   * CHAR} value are dropped. A value read from the column itself always passes.
   *
   * @throws ValueException when the column would round, truncate or replace the value
   */
  public static Object stored(Object value, ColumnType type) {
    if (value == null) {
      return null;
    }
    if (value instanceof Lob lob) {
      Lobs.requireRepertoire(lob, type);
      return lob;
    }
    return switch (type.family()) {
      case TEXT -> storedText((String) value, type);
      case EXACT_NUMBER -> storedNumber((BigDecimal) value, type);
      case FLOATING_POINT -> storedFloatingPoint((Double) value, type);
      case DATE_TIME -> storedDateTime((LocalDateTime) value, type);
      case DATE_TIME_ZONE -> storedInstant((Instant) value, type);
      case BINARY -> type.emptyIsNull() && ((byte[]) value).length == 0 ? null : value;
      case BOOLEAN, ENGINE_SPECIFIC -> value;
    };
  }

  /**
   * Whether two canonical values of one family are equal: {@code NULL} only to {@code NULL},
   * numbers by value ({@code 1} = {@code 1.00}), binary floating point bit for bit with every
   * {@code NaN} equal, binary byte for byte, anything else by {@code equals}.
   */
  public static boolean equal(Object a, Object b) {
    if (a == null || b == null) {
      return a == b;
    }
    if (a instanceof Lob || b instanceof Lob) {
      return Lobs.equal(a, b);
    }
    if (a instanceof BigDecimal x && b instanceof BigDecimal y) {
      return x.compareTo(y) == 0;
    }
    if (a instanceof byte[] x && b instanceof byte[] y) {
      return Arrays.equals(x, y);
    }
    // Double.equals compares doubleToLongBits: every NaN is equal, 0.0 and -0.0 are not
    return a.equals(b);
  }

  private static String storedText(String text, ColumnType type) {
    if (type.emptyIsNull() && text.isEmpty()) {
      return null;
    }
    Charset repertoire = type.repertoire();
    if (repertoire != null && !repertoire.newEncoder().canEncode(text)) {
      throw new ValueException(
          "the text holds a character that the target's character set "
              + type.characterSet()
              + " cannot store (it would be replaced)");
    }
    if (!type.fixedLength()) {
      if (type.maxLength() > 0 && text.codePointCount(0, text.length()) > type.maxLength()) {
        throw new ValueException(
            "the text is longer than the "
                + type.maxLength()
                + " characters of the target (its trailing blanks would be dropped)");
      }
      return text;
    }
    String trimmed = withoutTrailingBlanks(text);
    // an all-blank value keeps one blank where an empty text would be stored as NULL (Oracle
    // CHAR), so that it is still written as the non-null, blank-padded value it is
    return trimmed.isEmpty() && type.emptyIsNull() ? " " : trimmed;
  }

  /** Text without its trailing U+0020 blanks; a trailing tab or line break stays significant. */
  static String withoutTrailingBlanks(String text) {
    int end = text.length();
    while (end > 0 && text.charAt(end - 1) == ' ') {
      end--;
    }
    return text.substring(0, end);
  }

  private static BigDecimal storedNumber(BigDecimal number, ColumnType type) {
    if (number.signum() == 0) {
      // every exact column holds zero, whatever its precision and scale (NUMBER(2,2),
      // numeric(5,-2))
      return BigDecimal.ZERO;
    }
    BigDecimal value = number.stripTrailingZeros();
    Integer scale = type.scale();
    if (scale != null && value.scale() > scale) {
      throw new ValueException(
          "the number has more decimal digits than the target's scale of "
              + scale
              + " (the target would round it)");
    }
    if (type.digits() > 0) {
      int significant = value.precision();
      if (scale != null) {
        int integerDigits = significant - value.scale();
        if (integerDigits > type.digits() - scale) {
          throw new ValueException(
              "the number has more digits than the target's precision of " + type.digits());
        }
      } else if (significant > type.digits()) {
        throw new ValueException(
            "the number has more significant digits than the "
                + type.digits()
                + " the target keeps (the target would round it)");
      }
    }
    return value;
  }

  private static Double storedFloatingPoint(Double value, ColumnType type) {
    if (type.single() && !value.equals((double) value.floatValue())) {
      throw new ValueException(
          "the value has no exact single-precision form (the target would round it)");
    }
    return value;
  }

  private static LocalDateTime storedDateTime(LocalDateTime value, ColumnType type) {
    if (type.dateOnly() && !value.toLocalTime().equals(LocalTime.MIDNIGHT)) {
      throw new ValueException(
          "the value has a time of day, which the target's date type cannot hold");
    }
    requireFraction(value.getNano(), type);
    return value;
  }

  private static Instant storedInstant(Instant value, ColumnType type) {
    requireFraction(value.getNano(), type);
    return value;
  }

  private static void requireFraction(int nanos, ColumnType type) {
    int unit = 1;
    for (int i = type.fractionDigits(); i < 9; i++) {
      unit *= 10;
    }
    if (nanos % unit != 0) {
      throw new ValueException(
          "the value has a fraction of a second finer than the "
              + type.fractionDigits()
              + " digit(s) the target keeps (the target would round it)");
    }
  }
}
