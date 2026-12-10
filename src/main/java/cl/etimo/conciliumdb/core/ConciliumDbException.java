package cl.etimo.conciliumdb.core;

/**
 * Failure reported by ConciliumDb. Messages must never contain credentials, decrypted secrets, JDBC
 * URLs or row values.
 */
public class ConciliumDbException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  public ConciliumDbException(String message) {
    super(message);
  }

  public ConciliumDbException(String message, Throwable cause) {
    super(message, cause);
  }
}
