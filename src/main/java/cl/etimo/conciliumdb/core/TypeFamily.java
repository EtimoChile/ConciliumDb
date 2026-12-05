package cl.etimo.conciliumdb.core;

/**
 * Type families of the canonical value model (README.md > "Type conversions", DEC-020). Every
 * column type of a supported engine belongs to one family, which fixes the Java class of its
 * canonical values.
 */
public enum TypeFamily {
  /** Text: {@link String}. */
  TEXT,
  /** Exact number: {@link java.math.BigDecimal}. */
  EXACT_NUMBER,
  /** Binary floating point: {@link Double} (a single-precision value is held widened). */
  FLOATING_POINT,
  /** Date and timestamp without time zone: {@link java.time.LocalDateTime}. */
  DATE_TIME,
  /** Timestamp with time zone: {@link java.time.Instant}. */
  DATE_TIME_ZONE,
  /** Binary: {@code byte[]}. */
  BINARY,
  /** Boolean: {@link Boolean}. */
  BOOLEAN,
  /**
   * A type of one engine only (intervals, {@code json}, arrays, enums...), held in the engine's own
   * text form as a {@link String} and synchronized only between two databases of that engine.
   */
  ENGINE_SPECIFIC;

  /** Lower-case words for messages ({@code exact number}). */
  public String label() {
    return switch (this) {
      case TEXT -> "text";
      case EXACT_NUMBER -> "exact number";
      case FLOATING_POINT -> "binary floating point";
      case DATE_TIME -> "date and time";
      case DATE_TIME_ZONE -> "date and time with time zone";
      case BINARY -> "binary";
      case BOOLEAN -> "boolean";
      case ENGINE_SPECIFIC -> "engine-specific";
    };
  }
}
