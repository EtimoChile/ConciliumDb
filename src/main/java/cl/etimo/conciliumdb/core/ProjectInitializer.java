package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.Engines;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Writes template configuration files; never contains credentials. YAML and JSON files are read and
 * written with the YAML and JSON libraries, never as text (so comments and layout of an existing
 * YAML file are not preserved). Initialization is cumulative: files that exist are kept and only
 * what they do not yet contain is added. An existing transfer or database entry is never modified.
 */
public final class ProjectInitializer {

  /** Default engine of a new environment entry whose engine was not given. */
  public static final String DEFAULT_ENGINE = "oracle";

  /**
   * A transfer to initialize: upper-case source and target aliases and their engines in lower case
   * ({@code null} when the argument did not give them).
   */
  public record Pair(String source, String sourceEngine, String target, String targetEngine) {

    String label() {
      return source + ":" + target;
    }
  }

  /** Files created, files extended and files that needed nothing. */
  public record Report(List<Path> created, List<Path> updated, List<Path> unchanged) {}

  private record Change(Path file, String content, boolean existed) {}

  private static final JsonNodeFactory NODES = JsonNodeFactory.instance;

  private ProjectInitializer() {}

  /**
   * Parses one {@code --pair} argument: {@code SOURCE:TARGET} or {@code
   * ENGINE:SOURCE:ENGINE:TARGET}. Aliases are converted to upper case, engines to lower case.
   */
  public static Pair pair(String argument) {
    String[] parts = argument.split(":", -1);
    String sourceEngine = null;
    String targetEngine = null;
    String source;
    String target;
    if (parts.length == 2) {
      source = parts[0];
      target = parts[1];
    } else if (parts.length == 4) {
      sourceEngine = Engines.requireSupported(parts[0].toLowerCase(Locale.ROOT));
      source = parts[1];
      targetEngine = Engines.requireSupported(parts[2].toLowerCase(Locale.ROOT));
      target = parts[3];
    } else {
      throw new ConciliumDbException(
          "Invalid pair '" + argument + "': use SOURCE:TARGET or ENGINE:SOURCE:ENGINE:TARGET.");
    }
    source = source.toUpperCase(Locale.ROOT);
    target = target.toUpperCase(Locale.ROOT);
    Names.require(source, "source alias", "--pair");
    Names.require(target, "target alias", "--pair");
    return new Pair(source, sourceEngine, target, targetEngine);
  }

  /** Parses every {@code --pair} argument; at least one, unique after upper-casing. */
  public static List<Pair> pairs(List<String> arguments) {
    if (arguments.isEmpty()) {
      throw new ConciliumDbException("At least one pair is required (--pair SOURCE:TARGET).");
    }
    List<Pair> result = arguments.stream().map(ProjectInitializer::pair).toList();
    Set<String> seen = new HashSet<>();
    for (Pair p : result) {
      if (!seen.add(p.label())) {
        throw new ConciliumDbException("Pair " + p.label() + " is given more than once.");
      }
    }
    return result;
  }

  /**
   * Creates what is missing and adds what is not yet present: a transfer per pair in {@code
   * job.yml}, the {@code <SOURCE>.<TARGET>.tables.yml} template and empty hooks of every pair, the
   * source aliases in the source environment file, the target aliases in the target environment
   * file (one file when both layouts name the same environment) and an empty secret per alias.
   * Nothing is written when any existing file cannot be read or extended, or when two pairs give
   * one alias of one environment different engines.
   */
  public static Report init(
      Path jobDirectory, ConfigLayout sourceLayout, ConfigLayout targetLayout, List<Pair> pairs) {
    Path jobDir = jobDirectory.toAbsolutePath().normalize();
    Path jobFile = jobDir.resolve(JobConfig.FILE);
    List<Change> changes = new ArrayList<>();
    List<Path> unchanged = new ArrayList<>();

    plan(jobFile, planJob(jobFile, pairs), changes, unchanged);
    for (Pair pair : pairs) {
      Path tables = JobConfig.file(jobDir, pair.source(), pair.target(), ".tables.yml");
      plan(
          tables,
          Files.exists(tables) ? null : YamlFiles.write(tablesTemplate()),
          changes,
          unchanged);
      for (String hook : List.of(".pre.sql", ".post.sql")) {
        Path file = JobConfig.file(jobDir, pair.source(), pair.target(), hook);
        plan(file, Files.exists(file) ? null : "", changes, unchanged);
      }
    }

    // Databases per environment file, source first; one file when both name the same one.
    Map<Path, ConfigLayout> layouts = new LinkedHashMap<>();
    Map<Path, Map<String, String>> engines = new LinkedHashMap<>();
    layouts.put(sourceLayout.environmentFile(), sourceLayout);
    layouts.put(targetLayout.environmentFile(), targetLayout);
    for (Pair pair : pairs) {
      addEngine(engines, sourceLayout, pair.source(), pair.sourceEngine());
    }
    for (Pair pair : pairs) {
      addEngine(engines, targetLayout, pair.target(), pair.targetEngine());
    }
    for (Map.Entry<Path, Map<String, String>> entry : engines.entrySet()) {
      Path environmentFile = entry.getKey();
      ConfigLayout layout = layouts.get(environmentFile);
      Map<String, String> databases = entry.getValue();
      plan(
          environmentFile, planEnvironment(environmentFile, layout, databases), changes, unchanged);
      Path secretsFile = layout.secretsFile();
      plan(
          secretsFile,
          Files.exists(secretsFile)
              ? SecretsFile.withMissing(secretsFile, databases.keySet())
              : SecretsFile.create(secretsFile, databases.keySet()),
          changes,
          unchanged);
    }

    requireDistinct(changes, unchanged);
    List<Path> created = new ArrayList<>();
    List<Path> updated = new ArrayList<>();
    for (Change change : changes) {
      write(change.file(), change.content());
      (change.existed() ? updated : created).add(change.file());
    }
    return new Report(created, updated, unchanged);
  }

  /**
   * Fails when two planned files resolve to the same path (for example the job file and the
   * environment file of an environment named {@code job} when the configuration directory is the
   * job directory), since the second write would replace the first. Paths are compared ignoring
   * case, so the check also holds on case-insensitive file systems.
   */
  private static void requireDistinct(List<Change> changes, List<Path> unchanged) {
    Set<String> seen = new HashSet<>();
    List<Path> files = new ArrayList<>(unchanged);
    changes.forEach(c -> files.add(c.file()));
    for (Path file : files) {
      Path normalized = file.toAbsolutePath().normalize();
      if (!seen.add(normalized.toString().toLowerCase(Locale.ROOT))) {
        throw new ConciliumDbException(
            "Two configuration files resolve to the same path "
                + normalized
                + ": use a --config-dir outside the job directory or another environment name.");
      }
    }
  }

  /**
   * Records the engine of {@code alias} in the environment of {@code layout}: a given engine wins
   * over an unspecified one, two different given engines fail, none means the default.
   */
  private static void addEngine(
      Map<Path, Map<String, String>> engines, ConfigLayout layout, String alias, String engine) {
    Map<String, String> databases =
        engines.computeIfAbsent(layout.environmentFile(), f -> new LinkedHashMap<>());
    String current = databases.get(alias);
    if (current == null || current.isEmpty()) {
      databases.put(alias, engine == null ? "" : engine);
    } else if (engine != null && !engine.equals(current)) {
      throw new ConciliumDbException(
          "Alias "
              + alias
              + " of environment '"
              + layout.environment()
              + "' is given two engines: "
              + current
              + " and "
              + engine
              + ".");
    }
  }

  private static void plan(Path file, String content, List<Change> changes, List<Path> unchanged) {
    if (content == null) {
      unchanged.add(file);
    } else {
      changes.add(new Change(file, content, Files.exists(file)));
    }
  }

  private static String planJob(Path file, List<Pair> pairs) {
    ObjectNode root;
    ArrayNode transfers;
    if (Files.exists(file)) {
      root = YamlFiles.readObject(file, "Job file");
      YamlFiles.requireVersion(root, file);
      JobConfig.rejectRenamedKey(root, file);
      JsonNode existing = root.get("transfers");
      if (existing == null || existing.isNull()) {
        transfers = root.putArray("transfers");
      } else if (existing instanceof ArrayNode array) {
        transfers = array;
      } else {
        throw new ConciliumDbException("'transfers' in " + file + " must be a list.");
      }
    } else {
      root = NODES.objectNode();
      root.put("version", 1);
      transfers = root.putArray("transfers");
    }
    Set<String> present = new HashSet<>();
    for (JsonNode transfer : transfers) {
      JsonNode source = transfer.get("source");
      JsonNode target = transfer.get("target");
      if (source != null && source.isTextual() && target != null && target.isTextual()) {
        present.add(source.asText() + ":" + target.asText());
      }
    }
    boolean added = false;
    for (Pair pair : pairs) {
      if (present.add(pair.label())) {
        ObjectNode transfer = transfers.addObject();
        transfer.put("source", pair.source());
        transfer.put("target", pair.target());
        added = true;
      }
    }
    return added || !Files.exists(file) ? YamlFiles.write(root) : null;
  }

  private static String planEnvironment(
      Path file, ConfigLayout layout, Map<String, String> databases) {
    ObjectNode root;
    ObjectNode entries;
    if (Files.exists(file)) {
      root = YamlFiles.readObject(file, "Environment file");
      YamlFiles.requireVersion(root, file);
      String declared = YamlFiles.requiredText(root, "environment", file);
      if (!declared.equals(layout.environment())) {
        throw new ConciliumDbException(
            "Environment file "
                + file
                + " declares environment '"
                + declared
                + "', expected '"
                + layout.environment()
                + "'.");
      }
      JsonNode existing = root.get("databases");
      if (existing == null || existing.isNull()) {
        entries = root.putObject("databases");
      } else if (existing instanceof ObjectNode object) {
        entries = object;
      } else {
        throw new ConciliumDbException("'databases' in " + file + " must be a mapping.");
      }
    } else {
      root = NODES.objectNode();
      root.put("version", 1);
      root.put("environment", layout.environment());
      entries = root.putObject("databases");
    }
    boolean added = false;
    for (Map.Entry<String, String> db : databases.entrySet()) {
      if (!entries.has(db.getKey())) {
        String engine = db.getValue().isEmpty() ? DEFAULT_ENGINE : db.getValue();
        ObjectNode entry = entries.putObject(db.getKey());
        entry.put("engine", engine);
        entry.put(
            "jdbcUrl",
            "postgresql".equals(engine)
                ? "jdbc:postgresql://HOST:5432/DATABASE"
                : "jdbc:oracle:thin:@//HOST:1521/SERVICE");
        entry.put("username", "USERNAME");
        added = true;
      }
    }
    return added || !Files.exists(file) ? YamlFiles.write(root) : null;
  }

  private static ObjectNode tablesTemplate() {
    ObjectNode root = NODES.objectNode();
    root.putObject("source").put("schema", "SCHEMA_NAME");
    root.putObject("target").put("schema", "SCHEMA_NAME");
    ObjectNode table = root.putArray("tables").addObject();
    table.put("name", "TABLE_NAME");
    table.put("where", "COLUMN_NAME = 'VALUE'");
    return root;
  }

  private static void write(Path file, String content) {
    try {
      Files.createDirectories(file.getParent());
      Files.writeString(file, content, StandardCharsets.UTF_8);
    } catch (IOException e) {
      throw new ConciliumDbException("Unable to write " + file + ".");
    }
  }
}
