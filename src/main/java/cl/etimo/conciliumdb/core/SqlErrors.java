package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import java.sql.BatchUpdateException;
import java.sql.SQLException;

/**
 * Describes a database error without revealing row values, which drivers quote in their messages:
 * the kind of error, the constraint or column it names and its codes. The driver's own message is
 * shown only when the engine says it speaks of the statement alone.
 */
final class SqlErrors {

  private SqlErrors() {}

  static String describe(DatabaseEngine engine, SQLException e) {
    SQLException error = e;
    if (e instanceof BatchUpdateException) {
      // a batch's own message may quote the statement with its values, so the error it chains
      // is described instead
      if (e.getNextException() == null) {
        return describeWithoutMessage(engine, e);
      }
      error = e.getNextException();
    }
    if (engine.errorMessageIsSafe(error) && error.getMessage() != null) {
      return error.getMessage().lines().findFirst().orElse("") + codes(error);
    }
    return describeWithoutMessage(engine, error);
  }

  /** The kind and codes only, for statements whose message may hold values (hook variables). */
  static String describeWithoutMessage(DatabaseEngine engine, SQLException e) {
    return kind(e)
        + engine.errorSubject(e).map(subject -> " on " + subject).orElse("")
        + engine.errorCondition(e).map(condition -> ": " + condition).orElse("")
        + codes(e);
  }

  private static String kind(SQLException e) {
    String state = e.getSQLState() == null ? "" : e.getSQLState();
    if (state.startsWith("22")) {
      return "the database rejected a value";
    }
    if (state.startsWith("23")) {
      return "integrity constraint violation";
    }
    if (state.startsWith("08")) {
      return "connection failure";
    }
    if (state.startsWith("40")) {
      return "transaction rolled back by the database";
    }
    return "database error";
  }

  private static String codes(SQLException e) {
    return " (SQLState " + e.getSQLState() + ", error code " + e.getErrorCode() + ")";
  }
}
