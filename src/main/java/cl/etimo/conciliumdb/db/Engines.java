package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import java.util.List;

/** Names of the supported engines. The engine contract behind each name comes with PEND-003. */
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
}
