package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;
import java.util.List;

/** Names of the supported engines and their engine contracts. */
public final class Engines {

  /** Supported engine names, as written in the environment configuration. */
  public static final List<String> NAMES = List.of("oracle", "postgresql");

  private Engines() {}

  /** Returns {@code name} when it is a supported engine, or fails listing the supported ones. */
  public static String requireSupported(String name) {
    if (!NAMES.contains(name)) {
      throw new ConciliumDbException(
          "Unsupported engine '" + name + "'. Supported: " + NAMES + ".");
    }
    return name;
  }

  /** The engine contract of a supported engine. */
  public static DatabaseEngine engine(String name) {
    return switch (requireSupported(name)) {
      case "oracle" -> new OracleEngine();
      case "postgresql" -> new PostgresqlEngine();
      default -> throw new IllegalStateException(name);
    };
  }
}
