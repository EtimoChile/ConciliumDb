package cl.etimo.conciliumdb.core;

import java.sql.Connection;

/** Separates connection resolution from data operations; one resolver per environment. */
public interface ConnectionResolver {

  /**
   * Opens a connection to the physical database behind {@code databaseAlias}. A failure is a {@link
   * ConciliumDbException} that names the alias and the environment, never the JDBC URL, the user or
   * the password.
   */
  Connection resolve(String databaseAlias);
}
