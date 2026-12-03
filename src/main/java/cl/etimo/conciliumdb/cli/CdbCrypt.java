package cl.etimo.conciliumdb.cli;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.ConfigLayout;
import cl.etimo.conciliumdb.core.MasterKey;
import cl.etimo.conciliumdb.core.SecretsFile;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;

/** Entry point of {@code cdb-crypt}. */
public final class CdbCrypt {

  static final String USAGE =
      "Usage: cdb-crypt --environment qa [--job path/to/job-dir] [--config-dir dir]";

  private CdbCrypt() {}

  public static void main(String[] args) {
    System.exit(
        run(
            args,
            System.getenv(),
            Path.of(System.getProperty("user.home")),
            System.out,
            System.err));
  }

  /**
   * Runs the command and returns the exit code: {@code 0} on success, {@code 1} on failure.
   *
   * <p>{@code --job} is accepted so a {@code cdb-sync} command line can be reused as is; the
   * secrets file depends only on the environment, so its value is not read.
   */
  public static int run(
      String[] args, Map<String, String> env, Path homeDir, PrintStream out, PrintStream err) {
    if (CliArgs.isHelp(args)) {
      out.println(USAGE);
      return 0;
    }
    if (CliArgs.isVersion(args)) {
      out.println(Version.line("cdb-crypt"));
      return 0;
    }
    try {
      CliArgs cli = CliArgs.parse(args, Set.of("--job", "--environment", "--config-dir"), Set.of());
      String configDir = cli.value("--config-dir");
      ConfigLayout layout =
          ConfigLayout.of(
              cli.require("--environment"), configDir != null ? Path.of(configDir) : null, homeDir);
      byte[] key = MasterKey.loadOrCreate(env, homeDir);
      boolean updated = SecretsFile.encryptInPlace(layout.secretsFile(), key);
      out.println(
          (updated ? "Secrets encrypted: " : "No cleartext secrets to encrypt: ")
              + layout.secretsFile());
      return 0;
    } catch (ConciliumDbException e) {
      err.println("cdb-crypt: " + e.getMessage());
      err.println(USAGE);
      return 1;
    }
  }
}
