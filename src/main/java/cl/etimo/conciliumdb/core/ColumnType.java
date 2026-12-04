package cl.etimo.conciliumdb.core;

import java.nio.charset.Charset;
import java.util.Locale;

/**
 * What a column can store, as its engine describes it: the facts the canonical value model needs to
 * compare and convert values as the target would store them (README.md > "Comparing values",
 * DEC-007). Engines build it from their data dictionary; the {@code with...} methods return copies.
 *
 * @param engine engine name ({@code oracle}, {@code postgresql})
 * @param typeName type name as the data dictionary gives it ({@code VARCHAR2}, {@code numeric})
 * @param family the type family
 * @param sqlType the {@link java.sql.Types} code used to bind {@code NULL}
 * @param lob whether the column is a LOB ({@code CLOB}, {@code NCLOB}, {@code BLOB})
 * @param fixedLength text blank-padded to its length ({@code CHAR}): trailing blanks are not
 *     significant
 * @param emptyIsNull whether an empty text or binary value is stored as {@code NULL} (Oracle,
 *     except its LOBs)
 * @param characterSet the engine's name of the character set text is stored in, or {@code null}
 * @param repertoire the Java charset whose characters the column can store, or {@code null} when it
 *     stores every Unicode character or rejects the ones it cannot store on its own
 * @param maxLength variable-length text: the most characters (code points) it holds, checked
 *     because the engine would drop the excess trailing blanks silently (PostgreSQL {@code
 *     varchar(n)}); {@code 0} when it holds any length or rejects a longer value on its own
 * @param digits exact number: the declared precision when {@link #scale} is set, otherwise the most
 *     significant digits it keeps; {@code 0} for no limit
 * @param scale exact number: the declared scale, or {@code null} when the scale floats
 * @param single binary floating point of single precision
 * @param fractionDigits date and time: digits of a second's fraction it keeps (0 to 9)
 * @param dateOnly date and time: holds no time of day
 */
public record ColumnType(
    String engine,
    String typeName,
    TypeFamily family,
    int sqlType,
    boolean lob,
    boolean fixedLength,
    boolean emptyIsNull,
    String characterSet,
    Charset repertoire,
    int maxLength,
    int digits,
    Integer scale,
    boolean single,
    int fractionDigits,
    boolean dateOnly) {

  /** A type of {@code family} with no storage limits; refine it with the {@code with} methods. */
  public static ColumnType of(String engine, String typeName, TypeFamily family, int sqlType) {
    return new ColumnType(
        engine, typeName, family, sqlType, false, false, false, null, null, 0, 0, null, false, 9,
        false);
  }

  public ColumnType withLob(boolean value) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        value,
        fixedLength,
        emptyIsNull,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  public ColumnType withFixedLength(boolean value) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        value,
        emptyIsNull,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  public ColumnType withEmptyIsNull(boolean value) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        value,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  /** Text stored in {@code name}; {@code charset} as for {@link #repertoire}. */
  public ColumnType withCharacterSet(String name, Charset charset) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        emptyIsNull,
        name,
        charset,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  /** See {@link #maxLength}. */
  public ColumnType withMaxLength(int value) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        emptyIsNull,
        characterSet,
        repertoire,
        value,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  /** Exact number limits: see {@link #digits} and {@link #scale}. */
  public ColumnType withNumber(int digits, Integer scale) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        emptyIsNull,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  public ColumnType withSingle(boolean value) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        emptyIsNull,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        value,
        fractionDigits,
        dateOnly);
  }

  /** Date and time limits: see {@link #fractionDigits} and {@link #dateOnly}. */
  public ColumnType withTemporal(int fractionDigits, boolean dateOnly) {
    return new ColumnType(
        engine,
        typeName,
        family,
        sqlType,
        lob,
        fixedLength,
        emptyIsNull,
        characterSet,
        repertoire,
        maxLength,
        digits,
        scale,
        single,
        fractionDigits,
        dateOnly);
  }

  /** The type as messages name it: {@code VARCHAR2 (text)}. */
  public String describe() {
    return typeName + " (" + (lob ? "LOB, " : "") + family.label() + ")";
  }

  /** Whether {@code other} is the same engine-specific type of the same engine. */
  boolean sameEngineType(ColumnType other) {
    return engine.equals(other.engine)
        && typeName.toLowerCase(Locale.ROOT).equals(other.typeName.toLowerCase(Locale.ROOT));
  }
}
