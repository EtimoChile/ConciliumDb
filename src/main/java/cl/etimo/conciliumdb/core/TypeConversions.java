package cl.etimo.conciliumdb.core;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * Automatic conversions between type families (README.md > "Type conversions", DEC-016), accepted
 * only when exact both ways: converting the result back gives the original value. Conversions never
 * depend on the locale, the time zone or session settings.
 */
public final class TypeConversions {

  /**
   * A plain decimal numeral that reads back the same: optional {@code -}, digits without leading
   * zeros, optional {@code .} and digits. Trailing zeros of the fraction do not change the value.
   */
  private static final Pattern PLAIN_NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?");

  private static final DateTimeFormatter DATE =
      DateTimeFormatter.ofPattern("uuuu-MM-dd").withResolverStyle(ResolverStyle.STRICT);

  /** Parses a timestamp: a fraction, when present, has one to nine digits. */
  private static final DateTimeFormatter TIMESTAMP =
      new DateTimeFormatterBuilder()
          .appendPattern("uuuu-MM-dd HH:mm:ss")
          .optionalStart()
          .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
          .optionalEnd()
          .toFormatter()
          .withResolverStyle(ResolverStyle.STRICT);

  /** Writes a timestamp: the fraction without trailing zeros, none when it is zero. */
  private static final DateTimeFormatter TIMESTAMP_TEXT =
      new DateTimeFormatterBuilder()
          .appendPattern("uuuu-MM-dd HH:mm:ss")
          .appendFraction(ChronoField.NANO_OF_SECOND, 0, 9, true)
          .toFormatter();

  private TypeConversions() {}

  /**
   * Why a source column of type {@code source} cannot be synchronized into a target column of type
   * {@code target}, or empty when it can: the same family, the same engine-specific type of one
   * engine, or a pair of the conversion matrix, neither of them a LOB.
   */
  public static Optional<String> unsupported(ColumnType source, ColumnType target) {
    TypeFamily from = source.family();
    TypeFamily to = target.family();
    if (from == TypeFamily.ENGINE_SPECIFIC || to == TypeFamily.ENGINE_SPECIFIC) {
      if (from == to && source.sameEngineType(target)) {
        return Optional.empty();
      }
      return Optional.of(
          "engine-specific types are synchronized only into the same type of the same engine");
    }
    if (from == to) {
      return Optional.empty();
    }
    if (source.lob() || target.lob()) {
      return Optional.of("a LOB is not converted to or from another type family");
    }
    if (convertible(from, to)) {
      return Optional.empty();
    }
    if (pair(from, to, TypeFamily.DATE_TIME, TypeFamily.DATE_TIME_ZONE)) {
      return Optional.of(
          "a timestamp with time zone and one without are not converted (which time zone?)");
    }
    if (pair(from, to, TypeFamily.TEXT, TypeFamily.BOOLEAN)) {
      return Optional.of(
          "text is not converted to or from a boolean ('Y'/'N' and the like need a declared"
              + " mapping)");
    }
    if (pair(from, to, TypeFamily.TEXT, TypeFamily.BINARY)) {
      return Optional.of("binary is not converted to or from text (which encoding?)");
    }
    return Optional.of("there is no automatic conversion between these type families");
  }

  /**
   * Why two key columns cannot be merged, or empty when they can: a key is never converted, since a
   * number and its text sort differently, so both sides must share a family (and an engine-specific
   * type, which no engine orders, is never a key).
   */
  public static Optional<String> keyMismatch(ColumnType source, ColumnType target) {
    if (source.family() != target.family()) {
      return Optional.of(
          "key columns are never converted, so both sides must have the same type family");
    }
    return Optional.empty();
  }

  private static boolean convertible(TypeFamily from, TypeFamily to) {
    return pair(from, to, TypeFamily.BOOLEAN, TypeFamily.EXACT_NUMBER)
        || pair(from, to, TypeFamily.EXACT_NUMBER, TypeFamily.FLOATING_POINT)
        || pair(from, to, TypeFamily.EXACT_NUMBER, TypeFamily.TEXT)
        || pair(from, to, TypeFamily.FLOATING_POINT, TypeFamily.TEXT)
        || pair(from, to, TypeFamily.DATE_TIME, TypeFamily.TEXT);
  }

  private static boolean pair(TypeFamily from, TypeFamily to, TypeFamily a, TypeFamily b) {
    return (from == a && to == b) || (from == b && to == a);
  }

  /**
   * Converts a non-null value between two families of the matrix; the target's storage rules are
   * applied afterwards by {@link Values#toTarget}.
   *
   * @throws ValueException when the value cannot be converted exactly
   * @throws ConciliumDbException when the pair is not convertible (validation should have refused
   *     it)
   */
  static Object convert(Object value, ColumnType source, ColumnType target) {
    TypeFamily from = source.family();
    TypeFamily to = target.family();
    unsupported(source, target)
        .ifPresent(
            reason -> {
              throw new ConciliumDbException(
                  "Cannot convert "
                      + source.describe()
                      + " to "
                      + target.describe()
                      + ": "
                      + reason);
            });
    return switch (from) {
      case BOOLEAN -> ((Boolean) value) ? BigDecimal.ONE : BigDecimal.ZERO;
      case EXACT_NUMBER -> fromNumber((BigDecimal) value, source, target);
      case FLOATING_POINT -> fromFloatingPoint((Double) value, source, to);
      case DATE_TIME -> dateTimeText((LocalDateTime) value, source);
      case TEXT -> fromText((String) value, target);
      default -> throw new IllegalStateException("not convertible: " + from + " to " + to);
    };
  }

  private static Object fromNumber(BigDecimal number, ColumnType source, ColumnType target) {
    return switch (target.family()) {
      case BOOLEAN -> {
        if (number.compareTo(BigDecimal.ONE) == 0) {
          yield Boolean.TRUE;
        }
        if (number.signum() == 0) {
          yield Boolean.FALSE;
        }
        throw new ValueException("only the numbers 1 and 0 convert to a boolean");
      }
      case FLOATING_POINT -> {
        double converted = target.single() ? number.floatValue() : number.doubleValue();
        if (Double.isInfinite(converted) || new BigDecimal(converted).compareTo(number) != 0) {
          throw new ValueException("the number has no exact binary floating-point value");
        }
        yield converted;
      }
      case TEXT -> numberText(number, source);
      default -> throw new IllegalStateException("not convertible to " + target.family());
    };
  }

  /** Plain notation with the scale as stored: no exponent, no grouping. */
  static String numberText(BigDecimal number, ColumnType type) {
    BigDecimal value = number;
    Integer scale = type.scale();
    if (scale != null && scale > 0 && value.scale() < scale) {
      value = value.setScale(scale);
    } else if (value.scale() < 0) {
      value = value.setScale(0);
    }
    return value.toPlainString();
  }

  private static Object fromFloatingPoint(Double value, ColumnType source, TypeFamily to) {
    double d = value;
    String text = source.single() ? Float.toString((float) d) : Double.toString(d);
    if (to == TypeFamily.TEXT) {
      return text;
    }
    if (Double.isNaN(d) || Double.isInfinite(d)) {
      throw new ValueException("NaN and the infinities have no exact number");
    }
    BigDecimal number = new BigDecimal(text);
    double back = source.single() ? number.floatValue() : number.doubleValue();
    if (!value.equals(back)) {
      // only -0.0 reaches here: 0 reads back as +0.0
      throw new ValueException("negative zero has no exact number");
    }
    return number;
  }

  private static String dateTimeText(LocalDateTime value, ColumnType source) {
    if (source.dateOnly()) {
      return DATE.format(value.toLocalDate());
    }
    return TIMESTAMP_TEXT.format(value);
  }

  private static Object fromText(String text, ColumnType target) {
    return switch (target.family()) {
      case EXACT_NUMBER -> {
        if (!PLAIN_NUMBER.matcher(text).matches()) {
          throw new ValueException(
              "the text is not a plain decimal number (optional '-', digits without leading"
                  + " zeros, optional '.' and digits)");
        }
        BigDecimal number = new BigDecimal(text);
        if (number.signum() == 0 && text.startsWith("-")) {
          throw new ValueException("the text is a negative zero, which no number holds");
        }
        checkFractionReadsBack(text, number, target);
        yield number;
      }
      case FLOATING_POINT -> {
        String back;
        double parsed;
        try {
          if (target.single()) {
            float f = Float.parseFloat(text);
            back = Float.toString(f);
            parsed = f;
          } else {
            parsed = Double.parseDouble(text);
            back = Double.toString(parsed);
          }
        } catch (NumberFormatException e) {
          throw new ValueException("the text is not a binary floating-point number");
        }
        if (!back.equals(text)) {
          throw new ValueException(
              "the text is not the shortest decimal form of a binary floating-point number, so it"
                  + " would not read back the same");
        }
        yield parsed;
      }
      case DATE_TIME -> parseDateTime(text);
      default -> throw new IllegalStateException("not convertible to " + target.family());
    };
  }

  /**
   * The text's fraction must be the one the target's number reads back as text (see {@link
   * #numberText}): exactly the declared scale's digits, none for a scale of zero or less, and
   * without trailing zeros when the scale floats (Oracle {@code NUMBER} does not keep them).
   */
  private static void checkFractionReadsBack(String text, BigDecimal number, ColumnType target) {
    int fraction = Math.max(number.scale(), 0);
    Integer scale = target.scale();
    if (scale != null) {
      int expected = Math.max(scale, 0);
      if (fraction != expected) {
        throw new ValueException(
            "the text has "
                + fraction
                + " decimal places where the target's scale "
                + scale
                + " would read back "
                + expected
                + ", so it would not come back as the same text");
      }
    } else if (fraction > 0 && text.endsWith("0")) {
      throw new ValueException(
          "the text's fraction ends in zero, which the target would not keep, so it would not"
              + " come back as the same text");
    }
  }

  private static LocalDateTime parseDateTime(String text) {
    try {
      if (text.length() == 10) {
        return LocalDate.parse(text, DATE).atTime(LocalTime.MIDNIGHT);
      }
      String spaced = text.length() > 10 && text.charAt(10) == 'T' ? spacedAt10(text) : text;
      return LocalDateTime.parse(spaced, TIMESTAMP);
    } catch (DateTimeParseException e) {
      throw new ValueException(
          "the text is not a date ('yyyy-MM-dd') or a timestamp ('yyyy-MM-dd HH:mm:ss[.f]', also"
              + " with 'T')");
    }
  }

  private static String spacedAt10(String text) {
    return text.substring(0, 10) + ' ' + text.substring(11);
  }
}
