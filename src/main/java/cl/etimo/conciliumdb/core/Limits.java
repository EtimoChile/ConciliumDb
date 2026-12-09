package cl.etimo.conciliumdb.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/**
 * The limits on the number of inserts, updates and deletes of one table (README.md > "Tables file",
 * DEC-028). A kind that was not declared is {@code null} and is not checked.
 */
public record Limits(Limit inserts, Limit updates, Limit deletes) {

  /** No limit declared. */
  public static final Limits NONE = new Limits(null, null, null);

  /**
   * One limit: an absolute number, a percentage, both (each must hold), or none of them for {@code
   * unlimited}.
   *
   * @param max the most changes, or {@code null}
   * @param percent the most changes as a percentage of the larger of the source and target rows in
   *     scope, or {@code null}
   */
  public record Limit(Long max, BigDecimal percent) {

    /** Explicitly unbounded, for a table that legitimately exceeds the default. */
    public static final Limit UNLIMITED = new Limit(null, null);

    /** Whether it bounds anything. */
    public boolean bounded() {
      return max != null || percent != null;
    }

    /**
     * Why {@code changes} is over this limit, or {@code null} when it holds.
     *
     * @param base the larger of the source and target rows in scope
     */
    String violation(String kind, long changes, long base) {
      if (max != null && changes > max) {
        return changes + " " + kind + " exceed the limit of " + max;
      }
      if (percent != null
          && BigDecimal.valueOf(changes)
                  .multiply(BigDecimal.valueOf(100))
                  .compareTo(percent.multiply(BigDecimal.valueOf(base)))
              > 0) {
        return changes
            + " "
            + kind
            + " exceed the limit of "
            + percent.stripTrailingZeros().toPlainString()
            + "% of "
            + base
            + " row(s)";
      }
      return null;
    }
  }

  /**
   * What a protected environment limits when neither it nor the table says otherwise (DEC-030):
   * deletes 10%, inserts and updates 50%.
   */
  public static final Limits PROTECTED_DEFAULT =
      new Limits(
          new Limit(null, BigDecimal.valueOf(50)),
          new Limit(null, BigDecimal.valueOf(50)),
          new Limit(null, BigDecimal.TEN));

  private static final Set<String> KINDS = Set.of("inserts", "updates", "deletes");
  private static final Set<String> LIMIT_FIELDS = Set.of("max", "percent");

  /** The limits of {@code this}, and for each kind it does not declare, those of {@code base}. */
  public Limits over(Limits base) {
    return new Limits(
        inserts != null ? inserts : base.inserts,
        updates != null ? updates : base.updates,
        deletes != null ? deletes : base.deletes);
  }

  /** Whether any kind is bounded, so that a counting pass is needed. */
  public boolean bounded() {
    return (inserts != null && inserts.bounded())
        || (updates != null && updates.bounded())
        || (deletes != null && deletes.bounded());
  }

  /**
   * What exceeds the limits, one text per kind, or an empty string. Names no key or value.
   *
   * @param base the larger of the source and target rows in scope
   */
  String violations(Merge.Counts counts, long base) {
    StringBuilder text = new StringBuilder();
    check(text, "insert(s)", inserts, counts.inserts(), base);
    check(text, "update(s)", updates, counts.updates(), base);
    check(text, "delete(s)", deletes, counts.deletes(), base);
    return text.toString();
  }

  private static void check(StringBuilder text, String kind, Limit limit, long changes, long base) {
    String violation = limit == null ? null : limit.violation(kind, changes, base);
    if (violation != null) {
      text.append(text.isEmpty() ? "" : "; ").append(violation);
    }
  }

  /**
   * Reads a {@code limits} block; fails naming the file on an unknown kind or field or a value that
   * is not a limit.
   */
  static Limits parse(JsonNode node, Path file) {
    if (!(node instanceof ObjectNode object) || object.isEmpty()) {
      throw new ConciliumDbException("'limits' in " + file + " must be a non-empty mapping.");
    }
    for (Map.Entry<String, JsonNode> entry : object.properties()) {
      if (!KINDS.contains(entry.getKey())) {
        throw new ConciliumDbException(
            "Unknown field '" + entry.getKey() + "' in 'limits' of " + file + ".");
      }
    }
    return new Limits(
        limit(object, "inserts", file),
        limit(object, "updates", file),
        limit(object, "deletes", file));
  }

  private static Limit limit(ObjectNode limits, String kind, Path file) {
    JsonNode value = limits.get(kind);
    if (value == null) {
      return null;
    }
    String where = "'" + kind + "' of 'limits' in " + file;
    if (value.isTextual() && value.asText().equals("unlimited")) {
      return Limit.UNLIMITED;
    }
    if (value.isTextual() && value.asText().endsWith("%")) {
      return new Limit(
          null, percent(value.asText().substring(0, value.asText().length() - 1), where));
    }
    if (value instanceof ObjectNode object) {
      for (Map.Entry<String, JsonNode> entry : object.properties()) {
        if (!LIMIT_FIELDS.contains(entry.getKey())) {
          throw new ConciliumDbException(
              "Unknown field '" + entry.getKey() + "' in " + where + ".");
        }
      }
      if (object.isEmpty()) {
        throw new ConciliumDbException(where + " must give max, percent or both.");
      }
      JsonNode percent = object.get("percent");
      return new Limit(
          object.has("max") ? count(object.get("max"), where) : null,
          percent == null ? null : percent(percent.isNumber() ? percent.asText() : "?", where));
    }
    return new Limit(count(value, where), null);
  }

  private static long count(JsonNode value, String where) {
    if (!value.isIntegralNumber() || !value.canConvertToLong() || value.asLong() < 0) {
      throw new ConciliumDbException(
          where
              + " must be a number of rows (0 or more), a percentage such as 5%, both or"
              + " unlimited.");
    }
    return value.asLong();
  }

  private static BigDecimal percent(String text, String where) {
    try {
      BigDecimal percent = new BigDecimal(text.trim());
      if (percent.signum() >= 0 && percent.compareTo(BigDecimal.valueOf(100)) <= 0) {
        return percent;
      }
    } catch (NumberFormatException e) {
      // reported below
    }
    throw new ConciliumDbException(where + " must give a percentage between 0 and 100.");
  }
}
