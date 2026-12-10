package cl.etimo.conciliumdb.integration;

import cl.etimo.conciliumdb.cli.CdbDiff;
import cl.etimo.conciliumdb.cli.CdbSync;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

/**
 * Test helper for the integration tests: a job {@code SRC -> TGT} between two disposable databases,
 * written as real files and run through the commands with the real engines.
 */
public final class ApplyFixture {

  /** Connection data of one disposable database. */
  public record Server(String engine, String jdbcUrl, String username, String password) {}

  /** What a command printed and returned. */
  public record Run(int exitCode, String out, String err) {}

  private final Path job;
  private final Path config;
  private final Path home;
  private final Map<String, String> env;

  public ApplyFixture(Path dir, Server source, Server target) {
    try {
      this.job = Files.createTempDirectory(dir, "job");
      this.config = Files.createDirectories(job.resolve("config"));
      this.home = Files.createDirectories(job.resolve("home"));
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
    this.env =
        Map.of("CDB_IT_SRC_PASSWORD", source.password(), "CDB_IT_TGT_PASSWORD", target.password());
    release(target);
    write(job.resolve("job.yml"), "version: 1\ntransfers:\n  - source: SRC\n    target: TGT\n");
    write(
        config.resolve("it.yml"),
        "version: 1\nenvironment: it\ndatabases:\n"
            + database("SRC", source)
            + database("TGT", target));
  }

  /**
   * Gives the disposable target its unprotection marker for {@code it} (DEC-031). A PostgreSQL test
   * calls this before opening its own connection, so that the session gets the pinned search_path.
   */
  public static void release(Server server) {
    try (Connection connection =
            DriverManager.getConnection(server.jdbcUrl(), server.username(), server.password());
        Statement statement = connection.createStatement()) {
      String table = "CDB_UNPROTECTED";
      if ("postgresql".equalsIgnoreCase(String.valueOf(server.engine()))) {
        // The adapter reads the marker from the schema named after the user, not search_path.
        String schema = "\"" + server.username() + "\"";
        statement.execute("CREATE SCHEMA IF NOT EXISTS " + schema);
        // Creating that schema would move unqualified test tables into it under "$user", public.
        statement.execute("ALTER ROLE " + schema + " SET search_path TO public");
        table = schema + ".CDB_UNPROTECTED";
      }
      try {
        statement.execute("CREATE TABLE " + table + " (ENVIRONMENT VARCHAR(100))");
      } catch (SQLException e) {
        // already there from an earlier test
      }
      statement.execute("DELETE FROM " + table);
      statement.execute("INSERT INTO " + table + " VALUES ('it')");
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  private static String database(String alias, Server server) {
    return "  %s:%n    engine: %s%n    jdbcUrl: \"%s\"%n    username: \"%s\"%n"
        .formatted(alias, server.engine(), server.jdbcUrl(), server.username());
  }

  public ApplyFixture tables(String yaml) {
    write(job.resolve("SRC.TGT.tables.yml"), yaml);
    return this;
  }

  public ApplyFixture preHook(String sql) {
    write(job.resolve("SRC.TGT.pre.sql"), sql);
    return this;
  }

  public Run diff() {
    return run(false);
  }

  public Run sync() {
    return run(true);
  }

  private Run run(boolean sync) {
    String[] args = {
      "--job", job.toString(), "--environment", "it", "--config-dir", config.toString()
    };

    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ByteArrayOutputStream err = new ByteArrayOutputStream();
    try (PrintStream o = new PrintStream(out, true, StandardCharsets.UTF_8);
        PrintStream e = new PrintStream(err, true, StandardCharsets.UTF_8)) {
      int exit = sync ? CdbSync.run(args, env, home, o, e) : CdbDiff.run(args, env, home, o, e);
      return new Run(
          exit, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }
  }

  private static void write(Path file, String content) {
    try {
      Files.writeString(file, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }
}
