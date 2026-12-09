package cl.etimo.conciliumdb.cli;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.ConfigLayout;
import cl.etimo.conciliumdb.core.DefaultCredentialProvider;
import cl.etimo.conciliumdb.core.EnvironmentConfig;
import cl.etimo.conciliumdb.core.JdbcConnectionResolver;
import cl.etimo.conciliumdb.core.JobConfig;
import cl.etimo.conciliumdb.core.JobRunner;
import cl.etimo.conciliumdb.core.MasterKey;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** What {@code cdb-diff} and {@code cdb-sync} share: the command line and the environments. */
final class JobCommand {

  private JobCommand() {}

  /**
   * Parses the command line; a failure here is one of usage.
   *
   * @param writes whether the command writes to the target, which protected environments guard
   */
  static CliArgs parse(String[] args, boolean writes) {
    Set<String> options =
        new HashSet<>(Set.of("--job", "--environment", "--source-environment", "--config-dir"));
    // only a command that writes is confirmed; only one that does not reports the differences
    options.add(writes ? "--confirm" : "--report");
    CliArgs cli = CliArgs.parse(args, options, Set.of());
    cli.require("--environment");
    cli.require("--job");
    return cli;
  }

  /** Builds the runner of the job named by the command line. */
  static JobRunner runner(
      CliArgs cli,
      boolean writes,
      Map<String, String> env,
      Path homeDir,
      Function<String, DatabaseEngine> engines,
      PrintStream out,
      PrintStream err) {
    String environment = cli.require("--environment");
    String sourceEnvironment = cli.value("--source-environment");
    if (sourceEnvironment == null) {
      sourceEnvironment = environment;
    }
    String dir = cli.value("--config-dir");
    Path configDir = dir != null ? Path.of(dir) : null;
    ConfigLayout targetLayout = ConfigLayout.of(environment, configDir, homeDir);
    ConfigLayout sourceLayout = ConfigLayout.of(sourceEnvironment, configDir, homeDir);
    JobConfig job = JobConfig.load(Path.of(cli.require("--job")));

    String sourcePrefix = EnvironmentConfig.prefixFor(true, sourceEnvironment, environment);
    JobRunner.Side target =
        side(targetLayout, job.targetAliases(), env, EnvironmentConfig.PREFIX, homeDir, out);
    // before anything is read or any credential is used
    if (writes
        && target.environment().protectedEnvironment()
        && !environment.equals(cli.value("--confirm"))) {
      throw new ConciliumDbException(
          "Environment '"
              + environment
              + "' is protected: add --confirm "
              + environment
              + " to write to it.");
    }
    JobRunner.Side source =
        side(sourceLayout, job.sourceAliases(), env, sourcePrefix, homeDir, out);
    return new JobRunner(
        job, source, target, engines, out, err, writes ? cli.value("--confirm") : null);
  }

  private static JobRunner.Side side(
      ConfigLayout layout,
      Collection<String> aliases,
      Map<String, String> env,
      String prefix,
      Path homeDir,
      PrintStream out) {
    EnvironmentConfig environment =
        EnvironmentConfig.load(
            layout.environmentFile(), layout.environment(), aliases, env, prefix);
    return new JobRunner.Side(
        environment,
        new JdbcConnectionResolver(
            environment,
            new DefaultCredentialProvider(
                prefix,
                env,
                layout.secretsFile(),
                () -> MasterKey.load(env, homeDir),
                () -> MasterKey.loadOrCreate(env, homeDir),
                out::println)));
  }
}
