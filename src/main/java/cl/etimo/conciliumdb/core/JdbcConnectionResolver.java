package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.core.EnvironmentConfig.DatabaseSettings;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

/** Generic JDBC resolver: settings from the environment configuration, password from a provider. */
public final class JdbcConnectionResolver implements ConnectionResolver {

  private final EnvironmentConfig environment;
  private final PasswordProvider passwords;

  public JdbcConnectionResolver(EnvironmentConfig environment, PasswordProvider passwords) {
    this.environment = environment;
    this.passwords = passwords;
  }

  @Override
  public Connection resolve(String databaseAlias) {
    DatabaseSettings settings = environment.database(databaseAlias);
    String where =
        "database '" + databaseAlias + "' of environment '" + environment.environment() + "'";
    if (!settings.jdbcUrl().startsWith("jdbc:")) {
      throw new ConciliumDbException(
          "The jdbcUrl of "
              + where
              + " must start with 'jdbc:' (for example jdbc:postgresql://host/db).");
    }
    String password =
        passwords.password(environment.environment(), databaseAlias, settings.username());
    try {
      return DriverManager.getConnection(settings.jdbcUrl(), settings.username(), password);
    } catch (SQLException e) {
      if (e.getMessage() != null && e.getMessage().startsWith("No suitable driver")) {
        throw new ConciliumDbException(
            "No JDBC driver found for "
                + where
                + " (engine "
                + settings.engine()
                + "). Copy the driver jar into the 'drivers' folder of the installation.");
      }
      // The driver's message may quote the host, the user or the URL, so it is not propagated.
      throw new ConciliumDbException(
          "Unable to connect to "
              + where
              + " (SQLState "
              + e.getSQLState()
              + ", error code "
              + e.getErrorCode()
              + ").");
    }
  }
}
