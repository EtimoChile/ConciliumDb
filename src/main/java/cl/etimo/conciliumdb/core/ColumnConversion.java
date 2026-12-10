package cl.etimo.conciliumdb.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * A conversion declared for a column in the tables file, for the pairs that need information the
 * columns do not carry (README.md > "Declared conversions", DEC-027). Like the automatic ones it
 * goes one way and fails where the value would be lost or guessed.
 */
public sealed interface ColumnConversion {

  /**
   * Why this conversion does not apply to a source column of type {@code source} and a target
   * column of type {@code target}, or empty when it does.
   */
  Optional<String> unsupported(ColumnType source, ColumnType target);

  /**
   * Converts a non-null value; the target's storage rules are applied afterwards.
   *
   * @throws ValueException when the value has no single exact value in the target's family
   */
  Object convert(Object value, ColumnType source, ColumnType target);

  /**
   * The time zone in which the timestamps without time zone of this column are local times.
   *
   * @param zone a region or a fixed offset
   */
  record TimeZone(ZoneId zone) implements ColumnConversion {

    @Override
    public Optional<String> unsupported(ColumnType source, ColumnType target) {
      return families(
          source,
          target,
          TypeFamily.DATE_TIME,
          TypeFamily.DATE_TIME_ZONE,
          "'timeZone' converts between a timestamp with time zone and one without");
    }

    @Override
    public Object convert(Object value, ColumnType source, ColumnType target) {
      if (value instanceof LocalDateTime local) {
        if (local.equals(LocalDateTime.MIN) || local.equals(LocalDateTime.MAX)) {
          throw infinite();
        }
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        if (offsets.isEmpty()) {
          throw new ValueException(
              "the local time does not exist in the time zone " + zone + " (the clocks skip it)");
        }
        if (offsets.size() > 1) {
          throw ambiguous();
        }
        return local.toInstant(offsets.getFirst());
      }
      Instant instant = (Instant) value;
      if (instant.equals(OffsetDateTime.MIN.toInstant())
          || instant.equals(OffsetDateTime.MAX.toInstant())) {
        throw infinite();
      }
      LocalDateTime local = LocalDateTime.ofInstant(instant, zone);
      // two instants share this local time: it would not say which one it was
      if (zone.getRules().getValidOffsets(local).size() > 1) {
        throw ambiguous();
      }
      return local;
    }

    private ValueException ambiguous() {
      return new ValueException(
          "the local time happens twice in the time zone " + zone + " (the clocks repeat it)");
    }

    private static ValueException infinite() {
      return new ValueException("an infinite timestamp is not converted between time zones");
    }
  }

  /**
   * The two texts that write a boolean; matching is exact (case included).
   *
   * @param trueText the text of {@code true}
   * @param falseText the text of {@code false}
   */
  record BooleanText(String trueText, String falseText) implements ColumnConversion {

    @Override
    public Optional<String> unsupported(ColumnType source, ColumnType target) {
      Optional<String> reason =
          families(
              source,
              target,
              TypeFamily.TEXT,
              TypeFamily.BOOLEAN,
              "'boolean' converts between a boolean and text");
      if (reason.isPresent() || target.family() != TypeFamily.TEXT) {
        return reason;
      }
      try {
        Values.stored(trueText, target);
        Values.stored(falseText, target);
      } catch (ValueException e) {
        return Optional.of("the target cannot store the texts of 'boolean'");
      }
      return Optional.empty();
    }

    @Override
    public Object convert(Object value, ColumnType source, ColumnType target) {
      if (value instanceof Boolean flag) {
        return flag ? trueText : falseText;
      }
      String text = significant((String) value, source);
      if (text.equals(trueText)) {
        return Boolean.TRUE;
      }
      if (text.equals(falseText)) {
        return Boolean.FALSE;
      }
      throw new ValueException("the text is neither of the two declared in 'boolean'");
    }
  }

  /** How binary values are written as text. */
  enum Encoding implements ColumnConversion {
    /** Two hexadecimal digits per byte; written in upper case, read in either. */
    HEX,
    /** RFC 4648 with padding and no line breaks. */
    BASE64,
    /** The binary side holds the UTF-8 bytes of the text. */
    UTF_8;

    /** The name the tables file uses. */
    public String label() {
      return name().toLowerCase(Locale.ROOT).replace('_', '-');
    }

    @Override
    public Optional<String> unsupported(ColumnType source, ColumnType target) {
      return families(
          source,
          target,
          TypeFamily.TEXT,
          TypeFamily.BINARY,
          "'encoding' converts between binary and text");
    }

    @Override
    public Object convert(Object value, ColumnType source, ColumnType target) {
      if (!(value instanceof byte[] bytes)) {
        return bytes(significant((String) value, source));
      }
      String text = text(bytes);
      if (target.fixedLength() && text.endsWith(" ")) {
        throw new ValueException(
            "the bytes end in a blank, which a CHAR target cannot tell from its padding");
      }
      return text;
    }

    private String text(byte[] bytes) {
      return switch (this) {
        case HEX -> HexFormat.of().withUpperCase().formatHex(bytes);
        case BASE64 -> Base64.getEncoder().encodeToString(bytes);
        case UTF_8 -> {
          try {
            // a new decoder reports malformed input instead of replacing it
            yield StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
          } catch (CharacterCodingException e) {
            throw new ValueException("the bytes are not valid UTF-8");
          }
        }
      };
    }

    /** The bytes that {@code text} writes. */
    byte[] bytes(String text) {
      switch (this) {
        case HEX -> {
          try {
            return HexFormat.of().parseHex(text);
          } catch (IllegalArgumentException e) {
            throw new ValueException("the text is not hexadecimal (two digits per byte)");
          }
        }
        case BASE64 -> {
          try {
            byte[] bytes = Base64.getDecoder().decode(text);
            // the decoder also takes missing padding and stray bits, which would be dropped
            if (Base64.getEncoder().encodeToString(bytes).equals(text)) {
              return bytes;
            }
          } catch (IllegalArgumentException e) {
            // reported below, without the decoder's message: it may quote the value
          }
          throw new ValueException("the text is not base64 (RFC 4648 with padding)");
        }
        default -> {
          try {
            ByteBuffer encoded = StandardCharsets.UTF_8.newEncoder().encode(CharBuffer.wrap(text));
            byte[] bytes = new byte[encoded.remaining()];
            encoded.get(bytes);
            return bytes;
          } catch (CharacterCodingException e) {
            throw new ValueException("the text holds a character that UTF-8 cannot encode");
          }
        }
      }
    }
  }

  /** The declaration {@code node} of {@code column}; fails naming the file and the problem. */
  static ColumnConversion parse(String column, JsonNode node, Path file) {
    String where = "'conversions' of column '" + column + "' in " + file;
    if (!(node instanceof ObjectNode object) || object.size() != 1) {
      throw new ConciliumDbException(
          where + " must declare one of 'timeZone', 'boolean' or 'encoding'.");
    }
    Map.Entry<String, JsonNode> entry = object.properties().iterator().next();
    JsonNode value = entry.getValue();
    return switch (entry.getKey()) {
      case "timeZone" -> new TimeZone(zone(value, where));
      case "boolean" -> booleanText(value, where);
      case "encoding" -> encoding(value, where);
      default ->
          throw new ConciliumDbException(
              "Unknown field '" + entry.getKey() + "' in " + where + ".");
    };
  }

  private static ZoneId zone(JsonNode value, String where) {
    if (value.isTextual()) {
      try {
        return ZoneId.of(value.asText());
      } catch (DateTimeException e) {
        // reported below
      }
    }
    throw new ConciliumDbException(
        "'timeZone' in " + where + " must be a region (America/Santiago) or an offset ('+00:00').");
  }

  private static BooleanText booleanText(JsonNode value, String where) {
    if (!(value instanceof ObjectNode map)
        || map.size() != 2
        || !map.has("true")
        || !map.has("false")) {
      throw new ConciliumDbException(
          "'boolean' in " + where + " must map 'true' and 'false' to a text each.");
    }
    for (JsonNode text : map) {
      // a trailing blank would be lost in a CHAR column, and '' is NULL on Oracle
      if (!text.isTextual() || text.asText().isEmpty() || text.asText().endsWith(" ")) {
        throw new ConciliumDbException(
            "The texts of 'boolean' in "
                + where
                + " must be quoted, not empty and without trailing blanks.");
      }
    }
    String trueText = map.get("true").asText();
    String falseText = map.get("false").asText();
    if (trueText.equals(falseText)) {
      throw new ConciliumDbException("The texts of 'boolean' in " + where + " must differ.");
    }
    return new BooleanText(trueText, falseText);
  }

  private static Encoding encoding(JsonNode value, String where) {
    for (Encoding encoding : Encoding.values()) {
      if (value.isTextual() && encoding.label().equals(value.asText())) {
        return encoding;
      }
    }
    throw new ConciliumDbException("'encoding' in " + where + " must be hex, base64 or utf-8.");
  }

  private static Optional<String> families(
      ColumnType source, ColumnType target, TypeFamily a, TypeFamily b, String reason) {
    TypeFamily from = source.family();
    TypeFamily to = target.family();
    if (!((from == a && to == b) || (from == b && to == a))) {
      return Optional.of(reason);
    }
    if (source.lob() || target.lob()) {
      return Optional.of("a LOB is not converted to or from another type family");
    }
    return Optional.empty();
  }

  /** A text without the blanks that pad a {@code CHAR} column, which carry no value. */
  private static String significant(String text, ColumnType type) {
    return type.fixedLength() ? Values.withoutTrailingBlanks(text) : text;
  }
}
