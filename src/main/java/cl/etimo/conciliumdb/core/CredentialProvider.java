package cl.etimo.conciliumdb.core;

/** Source of database passwords, looked up by the {@code credential} name. */
public interface CredentialProvider {

  /**
   * Returns the password for {@code credential}. Callers must never log it; a failure is a {@link
   * ConciliumDbException} that names the credential and the source, never the password.
   */
  String password(String credential);
}
