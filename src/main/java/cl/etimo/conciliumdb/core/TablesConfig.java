package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.ReadQuery;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * A tables file, {@code <SOURCE>.<TARGET>.tables.yml} (README.md > "Tables file"): the schema of
 * each side and the tables to synchronize, in order. Unknown fields fail: a misspelled {@code
 * targetWhere} or {@code delete} must not be ignored.
 *
 * @param sourceSchema schema of the source, or {@code null} for the session's current one
 * @param targetSchema schema of the target, or {@code null} for the session's current one
 * @param nameCase how source names become target names when none is given
 */
public record TablesConfig(
    String sourceSchema, String targetSchema, NameCase nameCase, List<Table> tables) {

  /** README.md > "Names across engines". */
  public enum NameCase {
    EXACT,
    LOWER,
    UPPER;

    /** The target name of the source name {@code name}. */
    public String apply(String name) {
      return switch (this) {
        case EXACT -> name;
        case LOWER -> name.toLowerCase(Locale.ROOT);
        case UPPER -> name.toUpperCase(Locale.ROOT);
      };
    }
  }

  /**
   * One table; optional fields that were not given are {@code null} ({@code columns}, {@code
   * exclude} and {@code conversions} empty). {@code conversions} is keyed by source column.
   */
  public record Table(
      String name,
      String targetName,
      String where,
      String targetWhere,
      String hint,
      String targetHint,
      List<String> key,
      boolean delete,
      Map<String, String> columns,
      List<String> exclude,
      Limits limits,
      Map<String, ColumnConversion> conversions) {}

  private static final Set<String> ROOT_FIELDS = Set.of("source", "target", "tables");
  private static final Set<String> TABLE_FIELDS =
      Set.of(
          "name",
          "targetName",
          "where",
          "targetWhere",
          "hint",
          "targetHint",
          "key",
          "delete",
          "columns",
          "exclude",
          "limits",
          "conversions");

  /** Loads and checks a tables file; fails naming the file and the problem. */
  public static TablesConfig load(Path file) {
    ObjectNode root = YamlFiles.readObject(file, "Tables file");
    requireKnown(root, ROOT_FIELDS, "the top level", file);
    ObjectNode source = side(root, "source", Set.of("schema"), file);
    ObjectNode target = side(root, "target", Set.of("schema", "nameCase"), file);
    JsonNode entries = root.get("tables");
    if (entries == null || !entries.isArray() || entries.isEmpty()) {
      throw new ConciliumDbException("'tables' in " + file + " must be a non-empty list.");
    }
    List<Table> tables = new ArrayList<>();
    for (JsonNode entry : entries) {
      if (!(entry instanceof ObjectNode table)) {
        throw new ConciliumDbException(
            "Every entry of 'tables' in " + file + " must be a mapping.");
      }
      tables.add(table(table, file));
    }
    return new TablesConfig(
        source == null ? null : YamlFiles.optionalText(source, "schema", file),
        target == null ? null : YamlFiles.optionalText(target, "schema", file),
        nameCase(target == null ? null : YamlFiles.optionalText(target, "nameCase", file), file),
        List.copyOf(tables));
  }

  private static Table table(ObjectNode node, Path file) {
    requireKnown(node, TABLE_FIELDS, "a table", file);
    String name = YamlFiles.requiredText(node, "name", file);
    String hint = YamlFiles.optionalText(node, "hint", file);
    String targetHint = YamlFiles.optionalText(node, "targetHint", file);
    ReadQuery.requireHint(hint, "hint", name);
    ReadQuery.requireHint(targetHint, "targetHint", name);
    List<String> key = names(node, "key", file);
    if (node.has("key") && key.isEmpty()) {
      throw new ConciliumDbException("'key' in " + file + " must be a non-empty list.");
    }
    Map<String, String> columns = new LinkedHashMap<>();
    JsonNode map = node.get("columns");
    if (map != null && !map.isNull()) {
      if (!(map instanceof ObjectNode object)) {
        throw new ConciliumDbException("'columns' in " + file + " must be a mapping.");
      }
      for (Map.Entry<String, JsonNode> column : object.properties()) {
        columns.put(column.getKey(), YamlFiles.requiredText(object, column.getKey(), file));
      }
    }
    Map<String, ColumnConversion> conversions = new LinkedHashMap<>();
    JsonNode declared = node.get("conversions");
    if (declared != null && !declared.isNull()) {
      if (!(declared instanceof ObjectNode object)) {
        throw new ConciliumDbException("'conversions' in " + file + " must be a mapping.");
      }
      for (Map.Entry<String, JsonNode> column : object.properties()) {
        conversions.put(
            column.getKey(), ColumnConversion.parse(column.getKey(), column.getValue(), file));
      }
    }
    return new Table(
        name,
        YamlFiles.optionalText(node, "targetName", file),
        YamlFiles.optionalText(node, "where", file),
        YamlFiles.optionalText(node, "targetWhere", file),
        hint,
        targetHint,
        node.has("key") ? key : null,
        YamlFiles.optionalBoolean(node, "delete", file),
        columns,
        names(node, "exclude", file),
        node.has("limits") ? Limits.parse(node.get("limits"), file) : Limits.NONE,
        conversions);
  }

  private static List<String> names(ObjectNode node, String field, Path file) {
    JsonNode value = node.get(field);
    if (value == null || value.isNull()) {
      return List.of();
    }
    if (!value.isArray()) {
      throw new ConciliumDbException("'" + field + "' in " + file + " must be a list.");
    }
    List<String> names = new ArrayList<>();
    for (JsonNode name : value) {
      if (!name.isTextual() || name.asText().isBlank()) {
        throw new ConciliumDbException("'" + field + "' in " + file + " must list names.");
      }
      if (names.contains(name.asText())) {
        throw new ConciliumDbException(
            "'" + field + "' in " + file + " names '" + name.asText() + "' twice.");
      }
      names.add(name.asText());
    }
    return List.copyOf(names);
  }

  private static ObjectNode side(ObjectNode root, String field, Set<String> known, Path file) {
    JsonNode node = root.get(field);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!(node instanceof ObjectNode object)) {
      throw new ConciliumDbException("'" + field + "' in " + file + " must be a mapping.");
    }
    requireKnown(object, known, "'" + field + "'", file);
    return object;
  }

  private static void requireKnown(ObjectNode node, Set<String> known, String where, Path file) {
    for (Map.Entry<String, JsonNode> entry : node.properties()) {
      if (!known.contains(entry.getKey())) {
        throw new ConciliumDbException(
            "Unknown field '" + entry.getKey() + "' in " + where + " of " + file + ".");
      }
    }
  }

  private static NameCase nameCase(String value, Path file) {
    if (value == null) {
      return NameCase.EXACT;
    }
    return switch (value) {
      case "exact" -> NameCase.EXACT;
      case "lower" -> NameCase.LOWER;
      case "upper" -> NameCase.UPPER;
      default ->
          throw new ConciliumDbException(
              "'nameCase' in " + file + " must be exact, lower or upper.");
    };
  }
}
