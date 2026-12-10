package cl.etimo.conciliumdb;

import cl.etimo.conciliumdb.cli.CdbDiff;
import cl.etimo.conciliumdb.cli.CdbSync;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Test helper: a job {@code SRC -> TGT} between two in-memory databases, with its job directory and
 * environment {@code qa} written as real files.
 */
final class Workbench implements AutoCloseable {

  private final Path job;
  private final Path config;
  private final Path home;
  private final String sourceUrl;
  private final String targetUrl;
  private final Connection source;
  private final Connection target;
  H2Engine engine = new H2Engine();

  Workbench(Path dir) {
    try {
      this.job = Files.createDirectories(dir.resolve("job"));
      this.config = Files.createDirectories(dir.resolve("config"));
      this.home = Files.createDirectories(dir.resolve("home"));
      String id = UUID.randomUUID().toString().replace("-", "");
      this.sourceUrl = "jdbc:h2:mem:s" + id;
      this.targetUrl = "jdbc:h2:mem:t" + id;
      this.source = DriverManager.getConnection(sourceUrl, "sa", "");
      this.target = DriverManager.getConnection(targetUrl, "sa", "");
      marker("qa");
      write(job.resolve("job.yml"), "version: 1\ntransfers:\n  - source: SRC\n    target: TGT\n");
      environment(false);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** Releases the automatic protection of the target for {@code environment} (DEC-031). */
  void marker(String environment) {
    unmarked();
    target(
        "CREATE TABLE CDB_UNPROTECTED (ENVIRONMENT VARCHAR(100))",
        "INSERT INTO CDB_UNPROTECTED VALUES ('" + environment + "')");
  }

  /** Removes the marker, so that the target is protected automatically. */
  void unmarked() {
    target("DROP TABLE IF EXISTS CDB_UNPROTECTED");
  }

  void job(String yaml) {
    write(job.resolve("job.yml"), yaml);
  }

  void environment(boolean isProtected) {
    environment(isProtected ? "protected: true\n" : "");
  }

  /** The environment file with {@code top} lines after {@code environment: qa}. */
  void environment(String top) {
    write(
        config.resolve("qa.yml"),
        "version: 1\nenvironment: qa\n"
            + top
            + "databases:\n"
            + database("SRC", sourceUrl)
            + database("TGT", targetUrl));
  }

  private static String database(String alias, String url) {
    return "  " + alias + ":\n    engine: postgresql\n    jdbcUrl: " + url + "\n    username: sa\n";
  }

  void tables(String yaml) {
    write(job.resolve("SRC.TGT.tables.yml"), yaml);
  }

  void preHook(String sql) {
    write(job.resolve("SRC.TGT.pre.sql"), sql);
  }

  void postHook(String sql) {
    write(job.resolve("SRC.TGT.post.sql"), sql);
  }

  private static void write(Path file, String content) {
    try {
      Files.writeString(file, content);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /** Runs the statements on both databases. */
  void both(String... statements) {
    source(statements);
    target(statements);
  }

  void source(String... statements) {
    execute(source, statements);
  }

  void target(String... statements) {
    execute(target, statements);
  }

  private static void execute(Connection connection, String... statements) {
    try (Statement statement = connection.createStatement()) {
      for (String sql : statements) {
        statement.execute(sql);
      }
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  /** The rows of a query on the target, columns joined by {@code |}. */
  List<String> targetRows(String query) {
    try (Statement statement = target.createStatement();
        ResultSet rows = statement.executeQuery(query)) {
      List<String> result = new ArrayList<>();
      while (rows.next()) {
        List<String> values = new ArrayList<>();
        for (int i = 1; i <= rows.getMetaData().getColumnCount(); i++) {
          values.add(rows.getString(i));
        }
        result.add(String.join("|", values.stream().map(String::valueOf).toList()));
      }
      return result;
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }

  CliRun diff(String... extra) {
    return CliRun.run(
        (args, env, h, out, err) -> CdbDiff.run(args, env, h, this::engine, out, err),
        env(),
        home,
        args(extra));
  }

  CliRun sync(String... extra) {
    return CliRun.run(
        (args, env, h, out, err) -> CdbSync.run(args, env, h, this::engine, out, err),
        env(),
        home,
        args(extra));
  }

  private DatabaseEngine engine(String name) {
    return engine;
  }

  private static Map<String, String> env() {
    return Map.of("CDB_QA_SRC_PASSWORD", "", "CDB_QA_TGT_PASSWORD", "");
  }

  private String[] args(String... extra) {
    List<String> args =
        new ArrayList<>(
            List.of(
                "--job", job.toString(), "--environment", "qa", "--config-dir", config.toString()));
    args.addAll(Arrays.asList(extra));
    return args.toArray(String[]::new);
  }

  @Override
  public void close() {
    try {
      source.close();
      target.close();
    } catch (SQLException e) {
      throw new IllegalStateException(e);
    }
  }
}
