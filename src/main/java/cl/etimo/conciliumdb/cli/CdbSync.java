package cl.etimo.conciliumdb.cli;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.JobRunner;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Engines;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/** Entry point of {@code cdb-sync}. */
public final class CdbSync {

  static final String USAGE =
      "Usage: cdb-sync --job path/to/job-dir --environment qa [--source-environment dev]"
          + " [--config-dir dir] [--confirm qa]";

  private CdbSync() {}

  public static void main(String[] args) {
    System.exit(
        run(
            args,
            System.getenv(),
            Path.of(System.getProperty("user.home")),
            System.out,
            System.err));
  }

  /** Runs the command and returns the exit code: {@code 0} on success, {@code 1} on failure. */
  public static int run(
      String[] args, Map<String, String> env, Path homeDir, PrintStream out, PrintStream err) {
    return run(args, env, homeDir, Engines::engine, out, err);
  }

  /** Like {@link #run(String[], Map, Path, PrintStream, PrintStream)} with the given engines. */
  public static int run(
      String[] args,
      Map<String, String> env,
      Path homeDir,
      Function<String, DatabaseEngine> engines,
      PrintStream out,
      PrintStream err) {
    if (CliArgs.isHelp(args)) {
      out.println(USAGE);
      return 0;
    }
    if (CliArgs.isVersion(args)) {
      out.println(Version.line("cdb-sync"));
      return 0;
    }
    CliArgs cli;
    try {
      cli = JobCommand.parse(args, true);
    } catch (ConciliumDbException e) {
      err.println("cdb-sync: " + e.getMessage());
      err.println(USAGE);
      return 1;
    }
    try {
      JobRunner.Result result =
          JobCommand.runner(cli, true, env, homeDir, engines, out, err).apply();
      if (result.missed() > 0) {
        err.println(
            "cdb-sync: "
                + result.missed()
                + " update(s) or delete(s) affected no row (listed above), so the target is not"
                + " synchronized; run cdb-sync again.");
        return 1;
      }
      return 0;
    } catch (ConciliumDbException e) {
      err.println("cdb-sync: " + e.getMessage());
      return 1;
    } catch (RuntimeException e) {
      // the message of an unexpected failure could hold row values
      err.println("cdb-sync: unexpected failure (" + e.getClass().getName() + ").");
      return 1;
    }
  }
}
