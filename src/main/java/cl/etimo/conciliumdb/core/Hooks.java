package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * Runs the pre and post hooks of a step on the target, in autocommit (README.md > "SQL hooks",
 * DEC-009). Errors name the hook and the statement's position; neither the SQL nor variable values
 * are printed.
 */
final class Hooks {

  private Hooks() {}

  /** The statements of a hook file; a hook that does not exist is simply not run. */
  static List<SqlScript.Statement> read(Path file, DatabaseEngine engine) {
    if (!Files.exists(file)) {
      return List.of();
    }
    try {
      return SqlScript.statements(Files.readString(file, StandardCharsets.UTF_8), engine);
    } catch (IOException e) {
      throw new ConciliumDbException("Unable to read the hook " + file + " as UTF-8.");
    } catch (ConciliumDbException e) {
      throw new ConciliumDbException("Hook " + file + ": " + e.getMessage());
    }
  }

  static void run(
      Connection connection,
      DatabaseEngine engine,
      List<SqlScript.Statement> statements,
      HookVariables variables,
      String label,
      PrintStream out) {
    if (statements.isEmpty()) {
      return;
    }
    long start = System.nanoTime();
    long total = statements.stream().filter(s -> !s.assignment()).count();
    int position = 0;
    int run = 0;
    for (SqlScript.Statement hook : statements) {
      if (hook.assignment()) {
        String where = label + " cdb:set after statement " + position;
        try {
          List<String> names = variables.set(connection, hook.sql());
          out.println("  " + label + ": set " + String.join(", ", names));
        } catch (SQLException e) {
          throw failed(where, engine, variables.expand(hook.sql()), e);
        } catch (ConciliumDbException e) {
          throw new ConciliumDbException(where + ": " + e.getMessage());
        }
        continue;
      }
      position++;
      if (hook.guard() != null
          && !allows(connection, engine, hook.guard(), variables, label, position)) {
        continue;
      }
      String where = label + " statement " + position;
      HookVariables.Expanded expanded;
      try {
        expanded = variables.expand(hook.sql());
      } catch (ConciliumDbException e) {
        throw new ConciliumDbException(where + ": " + e.getMessage());
      }
      try (java.sql.Statement statement = variables.statement(connection, expanded)) {
        HookVariables.execute(statement, expanded);
      } catch (SQLException e) {
        throw failed(where, engine, expanded, e);
      }
      run++;
    }
    out.println(
        "  "
            + label
            + ": "
            + run
            + " of "
            + total
            + " statement(s) run in "
            + Durations.since(start));
  }

  /** Runs a guard query: {@code run-if} needs a row, {@code skip-if} needs none. */
  private static boolean allows(
      Connection connection,
      DatabaseEngine engine,
      SqlScript.Guard guard,
      HookVariables variables,
      String label,
      int position) {
    String where = label + " guard of statement " + position;
    HookVariables.Expanded expanded;
    try {
      expanded = variables.expand(guard.query());
    } catch (ConciliumDbException e) {
      throw new ConciliumDbException(where + ": " + e.getMessage());
    }
    try (java.sql.Statement statement = variables.statement(connection, expanded);
        ResultSet rows = HookVariables.executeQuery(statement, expanded)) {
      return rows.next() == guard.runIf();
    } catch (SQLException e) {
      throw failed(where, engine, expanded, e);
    }
  }

  private static ConciliumDbException failed(
      String where, DatabaseEngine engine, HookVariables.Expanded expanded, SQLException e) {
    return new ConciliumDbException(
        where
            + " failed: "
            + (expanded.holdsValues()
                ? SqlErrors.describeWithoutMessage(engine, e)
                : SqlErrors.describe(engine, e))
            + ".");
  }
}
