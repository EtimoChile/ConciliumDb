package cl.etimo.conciliumdb.cli;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.DiffReport;
import cl.etimo.conciliumdb.core.JobRunner;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Engines;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Map;
import java.util.function.Function;

/** Entry point of {@code cdb-diff}. */
public final class CdbDiff {

  static final String USAGE =
      "Usage: cdb-diff --job path/to/job-dir --environment qa [--source-environment dev]"
          + " [--config-dir dir] [--report differences.csv]";

  private CdbDiff() {}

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
   * Runs the command and returns the exit code: {@code 0} when every table is in sync, {@code 2}
   * when at least one row differs, {@code 1} on failure.
   */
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
      out.println(Version.line("cdb-diff"));
      return 0;
    }
    CliArgs cli;
    try {
      cli = JobCommand.parse(args, false);
    } catch (ConciliumDbException e) {
      err.println("cdb-diff: " + e.getMessage());
      err.println(USAGE);
      return 1;
    }
    try {
      JobRunner runner = JobCommand.runner(cli, false, env, homeDir, engines, out, err);
      String path = cli.value("--report");
      JobRunner.Result result;
      if (path == null) {
        result = runner.compare();
      } else {
        // created before any database is read, and removed unless the compare completes
        try (DiffReport report = DiffReport.create(Path.of(path))) {
          result = runner.compare(report);
          out.println("Report: " + report.complete() + " difference(s) written to " + path);
        }
      }
      return result.differences() == 0 ? 0 : 2;
    } catch (ConciliumDbException e) {
      err.println("cdb-diff: " + e.getMessage());
      return 1;
    } catch (RuntimeException e) {
      // the message of an unexpected failure could hold row values
      err.println("cdb-diff: unexpected failure (" + e.getClass().getName() + ").");
      return 1;
    }
  }
}
