package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.Engines;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Environment configuration: maps aliases to physical databases. Holds no passwords. Aliases follow
 * {@link Names}. Each field can also come from the {@code <prefix><ALIAS>_ENGINE}, {@code
 * <prefix><ALIAS>_URL} and {@code <prefix><ALIAS>_USER} environment variables, which win over the
 * file. The prefix is {@value #PREFIX}, or {@value #SOURCE_PREFIX} for the source aliases when the
 * source environment is not the target environment (see {@link #prefixFor}).
 *
 * @param protectedEnvironment whether the file declares {@code protected: true}, or, for the
 *     {@value #PREFIX} variables, {@code CDB_PROTECTED} is {@code true}
 * @param limits the default limits of a protected environment file (DEC-028); none otherwise
 */
public record EnvironmentConfig(
    String environment,
    Map<String, DatabaseSettings> databases,
    boolean protectedEnvironment,
    Limits limits) {

  /** An environment without default limits. */
  public EnvironmentConfig(
      String environment, Map<String, DatabaseSettings> databases, boolean protectedEnvironment) {
    this(environment, databases, protectedEnvironment, Limits.NONE);
  }

  /** Prefix of the variables of the target aliases, and of the source aliases of the same one. */
  public static final String PREFIX = "CDB_";

  /** Prefix of the variables of the source aliases when the source is another environment. */
  public static final String SOURCE_PREFIX = "CDB_SOURCE_";

  /** Variable that protects an environment when it has no file (or in addition to it). */
  public static final String PROTECTED_VARIABLE = PREFIX + "PROTECTED";

  /**
   * Connection settings of one alias. {@code credential} names a secret (default: the alias), it is
   * not a password.
   */
  public record DatabaseSettings(
      String engine, String jdbcUrl, String username, String credential) {

    /** Omits the JDBC URL and the user so they never reach logs. */
    @Override
    public String toString() {
      return "DatabaseSettings[engine=" + engine + ", credential=" + credential + "]";
    }
  }

  private static final String[] FIELDS = {"ENGINE", "URL", "USER"};

  /**
   * Returns the variable prefix of one side: {@value #SOURCE_PREFIX} for the source when the source
   * environment differs from the target environment, {@value #PREFIX} otherwise.
   */
  public static String prefixFor(
      boolean source, String sourceEnvironment, String targetEnvironment) {
    return source && !sourceEnvironment.equals(targetEnvironment) ? SOURCE_PREFIX : PREFIX;
  }

  /** Name of the variable holding a field ({@code ENGINE}, {@code URL}, {@code USER}). */
  public static String variableName(String prefix, String alias, String field) {
    return prefix + alias + "_" + field;
  }

  /**
   * The limits of a table that declares none: those of the environment file, and for each kind it
   * does not declare, {@link Limits#PROTECTED_DEFAULT} when the environment is protected or the
   * target database has no unprotection marker (DEC-031).
   */
  public Limits defaultLimits(boolean unmarkedDatabase) {
    return protectedEnvironment || unmarkedDatabase
        ? limits.over(Limits.PROTECTED_DEFAULT)
        : limits;
  }

  /** Returns the settings of an alias or fails naming the alias and environment. */
  public DatabaseSettings database(String alias) {
    DatabaseSettings settings = databases.get(alias);
    if (settings == null) {
      throw new ConciliumDbException(
          "Alias '" + alias + "' is not defined in environment '" + environment + "'.");
    }
    return settings;
  }

  /**
   * Loads the environment: {@code file} (optional when every alias in {@code aliases} is fully
   * defined by variables) overlaid with the {@code <prefix><ALIAS>_*} variables.
   */
  public static EnvironmentConfig load(
      Path file,
      String expectedEnvironment,
      Collection<String> aliases,
      Map<String, String> env,
      String prefix) {
    Map<String, Map<String, String>> raw = new LinkedHashMap<>();
    boolean fileExists = Files.exists(file);
    FileSettings settings =
        fileExists
            ? readFile(file, expectedEnvironment, raw)
            : new FileSettings(false, Limits.NONE);
    boolean fileProtected = settings.isProtected();
    for (String alias : aliases) {
      Names.require(alias, "database alias", "the job");
      raw.computeIfAbsent(alias, k -> new LinkedHashMap<>());
    }
    Map<String, DatabaseSettings> result = new LinkedHashMap<>();
    for (Map.Entry<String, Map<String, String>> entry : raw.entrySet()) {
      String alias = entry.getKey();
      Map<String, String> fields = entry.getValue();
      for (String field : FIELDS) {
        String value = env.get(variableName(prefix, alias, field));
        if (value != null && !value.isBlank()) {
          fields.put(field, value);
        }
      }
      result.put(alias, settings(alias, fields, file, fileExists, prefix));
    }
    if (!fileExists && result.isEmpty()) {
      throw new ConciliumDbException("Environment file not found: " + file);
    }
    boolean variableProtected = PREFIX.equals(prefix) && protectedVariable(env);
    return new EnvironmentConfig(
        expectedEnvironment,
        Map.copyOf(result),
        fileProtected || variableProtected,
        settings.limits());
  }

  private static boolean protectedVariable(Map<String, String> env) {
    String value = env.get(PROTECTED_VARIABLE);
    // Set but empty (an unsubstituted template, say) is an error, never a silent "not protected".
    if (value == null || value.equals("false")) {
      return false;
    }
    if (value.equals("true")) {
      return true;
    }
    throw new ConciliumDbException(PROTECTED_VARIABLE + " must be 'true' or 'false'.");
  }

  private static DatabaseSettings settings(
      String alias, Map<String, String> fields, Path file, boolean fileExists, String prefix) {
    for (String field : FIELDS) {
      if (!fields.containsKey(field)) {
        String variable = variableName(prefix, alias, field);
        throw new ConciliumDbException(
            fileExists
                ? "Database '"
                    + alias
                    + "' is not fully defined: set it in "
                    + file
                    + " or set "
                    + variable
                    + "."
                : "Environment file not found: " + file + " (alternatively set " + variable + ").");
      }
    }
    String engine = Engines.requireSupported(fields.get("ENGINE"));
    return new DatabaseSettings(
        engine, fields.get("URL"), fields.get("USER"), fields.getOrDefault("CREDENTIAL", alias));
  }

  /** What the file declares besides its databases. */
  private record FileSettings(boolean isProtected, Limits limits) {}

  /** Reads the file into {@code raw}; returns whether it is protected and its default limits. */
  private static FileSettings readFile(
      Path file, String expectedEnvironment, Map<String, Map<String, String>> raw) {
    ObjectNode root = YamlFiles.readObject(file, "Environment file");
    YamlFiles.requireVersion(root, file);
    String environment = YamlFiles.requiredText(root, "environment", file);
    if (!environment.equals(expectedEnvironment)) {
      throw new ConciliumDbException(
          "Environment file "
              + file
              + " declares environment '"
              + environment
              + "', expected '"
              + expectedEnvironment
              + "'.");
    }
    boolean isProtected = YamlFiles.optionalBoolean(root, "protected", file);
    Limits limits = Limits.NONE;
    if (root.has("limits")) {
      if (!isProtected) {
        throw new ConciliumDbException(
            "'limits' in "
                + file
                + " needs 'protected: true': it sets the defaults of a"
                + " protected environment.");
      }
      limits = Limits.parse(root.get("limits"), file);
    }
    FileSettings settings = new FileSettings(isProtected, limits);
    JsonNode databases = root.get("databases");
    if (databases == null || databases.isNull()) {
      return settings;
    }
    if (!(databases instanceof ObjectNode)) {
      throw new ConciliumDbException("'databases' in " + file + " must be a mapping.");
    }
    for (Map.Entry<String, JsonNode> entry : databases.properties()) {
      Names.require(entry.getKey(), "database alias", file.toString());
      JsonNode node = entry.getValue();
      if (!(node instanceof ObjectNode)) {
        throw new ConciliumDbException(
            "Database '" + entry.getKey() + "' in " + file + " must be a mapping.");
      }
      Map<String, String> fields = new LinkedHashMap<>();
      put(fields, "ENGINE", YamlFiles.optionalText(node, "engine", file));
      put(fields, "URL", YamlFiles.optionalText(node, "jdbcUrl", file));
      put(fields, "USER", YamlFiles.optionalText(node, "username", file));
      String credential = YamlFiles.optionalText(node, "credential", file);
      if (credential != null) {
        Names.require(credential, "credential name", file.toString());
        fields.put("CREDENTIAL", credential);
      }
      raw.put(entry.getKey(), fields);
    }
    return settings;
  }

  private static void put(Map<String, String> fields, String name, String value) {
    if (value != null) {
      fields.put(name, value);
    }
  }
}
