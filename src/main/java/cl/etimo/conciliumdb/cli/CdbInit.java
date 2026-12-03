package cl.etimo.conciliumdb.cli;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.ConfigLayout;
import cl.etimo.conciliumdb.core.MasterKey;
import cl.etimo.conciliumdb.core.ProjectInitializer;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Entry point of {@code cdb-init}. */
public final class CdbInit {

  static final String USAGE =
      """
      Usage: cdb-init --job path/to/job-dir --environment qa \
      --pair SOURCE:TARGET [--pair ENGINE:SOURCE:ENGINE:TARGET ...] \
      [--source-environment dev] [--config-dir dir]
        ENGINE is oracle or postgresql (default oracle); aliases are upper-cased automatically.
        Example: --pair CRM:CRM --pair oracle:GL:postgresql:GL_COPY
        The job is a directory holding job.yml; existing files and entries are never overwritten.\
      """;

  private CdbInit() {}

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
    if (CliArgs.isHelp(args)) {
      out.println(USAGE);
      return 0;
    }
    if (CliArgs.isVersion(args)) {
      out.println(Version.line("cdb-init"));
      return 0;
    }
    try {
      CliArgs cli =
          CliArgs.parse(
              args,
              Set.of("--job", "--environment", "--source-environment", "--config-dir"),
              Set.of(),
              Set.of("--pair"));
      Path jobDir = Path.of(cli.require("--job"));
      String configDirValue = cli.value("--config-dir");
      Path configDir = configDirValue != null ? Path.of(configDirValue) : null;
      String environment = cli.require("--environment");
      String sourceEnvironment =
          cli.value("--source-environment") != null
              ? cli.value("--source-environment")
              : environment;
      ConfigLayout targetLayout = ConfigLayout.of(environment, configDir, homeDir);
      ConfigLayout sourceLayout = ConfigLayout.of(sourceEnvironment, configDir, homeDir);
      List<ProjectInitializer.Pair> pairs = ProjectInitializer.pairs(cli.values("--pair"));
      ProjectInitializer.Report report =
          ProjectInitializer.init(jobDir, sourceLayout, targetLayout, pairs);
      // Only after the configuration was written, so a failed run creates no key.
      MasterKey.loadOrCreate(env, homeDir);
      report.created().forEach(p -> out.println("Created: " + p));
      report.updated().forEach(p -> out.println("Updated: " + p));
      report.unchanged().forEach(p -> out.println("Unchanged: " + p));
      return 0;
    } catch (ConciliumDbException e) {
      err.println("cdb-init: " + e.getMessage());
      err.println(USAGE);
      return 1;
    }
  }
}
