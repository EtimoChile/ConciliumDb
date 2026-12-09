package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import java.util.ArrayList;
import java.util.List;

/**
 * Splits an SQL hook script into statements, as InitiumDb does.
 *
 * <p>Statements end with {@code ;}. Semicolons inside single-quoted literals, double-quoted
 * identifiers, line comments, block comments and the engine's own quoted sections do not split.
 * Comments are kept in the statement exactly as written, because they can be meaningful to the
 * database (optimizer hints, for example); a chunk made only of comments and whitespace is not a
 * statement and is dropped. Procedural blocks (PL/SQL, dollar-quoted bodies) are not supported by
 * design (InitiumDb DEC-007): PL/SQL would be split at its inner semicolons, and a body holding one
 * is refused.
 *
 * <p>Conditional execution (DEC-009, InitiumDb DEC-010) is a line comment before a statement:
 *
 * <pre>
 * -- cdb:skip-if SELECT 1 FROM app_config WHERE k = 'seeded'
 * INSERT INTO app_config (k, v) VALUES ('seeded', '1');
 * </pre>
 *
 * {@code cdb:run-if} runs the statement only when the guard query returns a row, {@code
 * cdb:skip-if} runs it only when the guard returns none. The guard is the rest of the line, with no
 * semicolon needed. A directive applies to the next statement only, and the directive line is not
 * sent to the database. Every other comment, including block comments, has no special meaning. To
 * keep a typo from silently running a statement that was meant to be conditional, any line comment
 * starting with {@code cdb:} must be a valid directive, with one guard, before the statement.
 *
 * <p>{@code cdb:set <query>} (InitiumDb DEC-020) stands alone between statements: it becomes an
 * assignment ({@link Statement#assignment()}) whose {@code sql} is the query that sets hook
 * variables.
 */
public final class SqlScript {

  /** Runs the statement when a row is returned ({@code runIf}) or when none is. */
  public record Guard(boolean runIf, String query) {}

  /**
   * One statement to execute; {@code guard} is {@code null} when it is unconditional. An {@code
   * assignment} is a {@code cdb:set} directive: {@code sql} is its query and it has no guard.
   */
  public record Statement(String sql, Guard guard, boolean assignment) {}

  private static final String SET = "cdb:set";

  private SqlScript() {}

  public static List<Statement> statements(String script, DatabaseEngine engine) {
    List<Statement> statements = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    Guard[] pending = new Guard[1];
    int i = 0;
    int n = script.length();
    while (i < n) {
      char c = script.charAt(i);
      int section = script.startsWith("--", i) ? -1 : engine.quotedSectionEnd(script, i);
      if (section > i) {
        i = copySection(script, i, section, engine, current);
      } else if (c == '\'' || c == '"') {
        i = copyQuoted(script, i, current);
      } else if (c == '-' && i + 1 < n && script.charAt(i + 1) == '-') {
        int end = script.indexOf('\n', i);
        end = end < 0 ? n : end;
        String comment = script.substring(i, end);
        String assignment = assignment(comment);
        Guard guard = assignment == null ? directive(comment) : null;
        if (assignment != null) {
          if (pending[0] != null) {
            throw new ConciliumDbException(
                "A cdb:run-if or cdb:skip-if directive must be followed by its statement, not by "
                    + SET
                    + ".");
          }
          if (hasCode(current.toString(), engine)) {
            throw new ConciliumDbException(SET + " must come between statements, not inside one.");
          }
          statements.add(new Statement(assignment, null, true));
        } else if (guard == null) {
          current.append(comment);
        } else {
          if (pending[0] != null) {
            throw new ConciliumDbException("Only one cdb directive is allowed per statement.");
          }
          if (hasCode(current.toString(), engine)) {
            throw new ConciliumDbException(
                "A cdb directive must come before the statement it controls.");
          }
          pending[0] = guard;
        }
        i = end;
      } else if (c == '/' && i + 1 < n && script.charAt(i + 1) == '*') {
        int end = script.indexOf("*/", i + 2);
        if (end < 0) {
          throw new ConciliumDbException("Unterminated comment in SQL script.");
        }
        current.append(script, i, end + 2);
        i = end + 2;
      } else if (c == ';') {
        add(statements, current, pending, engine);
        i++;
      } else {
        current.append(c);
        i++;
      }
    }
    add(statements, current, pending, engine);
    return statements;
  }

  /** Returns the query of a {@code cdb:set} line comment, or {@code null} for any other. */
  private static String assignment(String comment) {
    String body = comment.substring(2).strip();
    int space = indexOfWhitespace(body);
    if (!(space < 0 ? body : body.substring(0, space)).equals(SET)) {
      return null;
    }
    String query = query(body, space);
    if (query.isEmpty()) {
      throw new ConciliumDbException("Directive " + SET + " needs a query on the same line.");
    }
    return query;
  }

  /** Returns the guard of a {@code cdb:} line comment, or {@code null} for any other comment. */
  private static Guard directive(String comment) {
    String body = comment.substring(2).strip();
    if (!body.startsWith("cdb:")) {
      return null;
    }
    int space = indexOfWhitespace(body);
    String name = space < 0 ? body : body.substring(0, space);
    boolean runIf;
    if (name.equals("cdb:run-if")) {
      runIf = true;
    } else if (name.equals("cdb:skip-if")) {
      runIf = false;
    } else {
      throw new ConciliumDbException(
          "Unknown directive '" + name + "' (expected cdb:run-if, cdb:skip-if or cdb:set).");
    }
    String query = query(body, space);
    if (query.isEmpty()) {
      throw new ConciliumDbException(
          "Directive " + name + " needs a guard query on the same line.");
    }
    return new Guard(runIf, query);
  }

  /** The rest of the directive line after its name, without a trailing {@code ;}. */
  private static String query(String body, int space) {
    String query = space < 0 ? "" : body.substring(space).strip();
    if (query.endsWith(";")) {
      query = query.substring(0, query.length() - 1).strip();
    }
    return query;
  }

  private static int indexOfWhitespace(String text) {
    for (int i = 0; i < text.length(); i++) {
      if (Character.isWhitespace(text.charAt(i))) {
        return i;
      }
    }
    return -1;
  }

  /** Copies one of the engine's own quoted sections, which ends at {@code end}. */
  private static int copySection(
      String script, int start, int end, DatabaseEngine engine, StringBuilder out) {
    if (end == DatabaseEngine.UNTERMINATED) {
      throw new ConciliumDbException(
          script.startsWith("/*", start)
              ? "Unterminated comment in SQL script."
              : "Unterminated string literal in SQL script.");
    }
    String section = script.substring(start, end);
    if (engine.procedureBody(script, start) && section.indexOf(';') >= 0) {
      throw new ConciliumDbException(
          "A quoted body holding ';' is not supported: hooks take no procedural blocks.");
    }
    out.append(section);
    return end;
  }

  /** Copies a single-quoted literal or double-quoted identifier; a doubled quote is an escape. */
  private static int copyQuoted(String script, int start, StringBuilder out) {
    char quote = script.charAt(start);
    int n = script.length();
    out.append(quote);
    int i = start + 1;
    while (i < n) {
      char d = script.charAt(i++);
      out.append(d);
      if (d == quote) {
        if (i < n && script.charAt(i) == quote) {
          out.append(quote);
          i++;
        } else {
          return i;
        }
      }
    }
    throw new ConciliumDbException(
        quote == '"'
            ? "Unterminated quoted identifier in SQL script."
            : "Unterminated string literal in SQL script.");
  }

  private static void add(
      List<Statement> statements, StringBuilder current, Guard[] pending, DatabaseEngine engine) {
    String sql = current.toString().strip();
    current.setLength(0);
    Guard guard = pending[0];
    pending[0] = null;
    if (hasCode(sql, engine)) {
      statements.add(new Statement(sql, guard, false));
    } else if (guard != null) {
      throw new ConciliumDbException(
          "Directive cdb:"
              + (guard.runIf() ? "run-if" : "skip-if")
              + " has no statement after it.");
    }
  }

  /** Returns {@code true} when the text has something other than whitespace and comments. */
  private static boolean hasCode(String text, DatabaseEngine engine) {
    int i = 0;
    int n = text.length();
    while (i < n) {
      char c = text.charAt(i);
      if (Character.isWhitespace(c)) {
        i++;
      } else if (text.startsWith("--", i)) {
        int eol = text.indexOf('\n', i);
        i = eol < 0 ? n : eol + 1;
      } else if (text.startsWith("/*", i)) {
        // some engines nest comments
        int nested = engine.quotedSectionEnd(text, i);
        i = nested > i ? nested : text.indexOf("*/", i + 2) + 2;
      } else {
        return true;
      }
    }
    return false;
  }
}
