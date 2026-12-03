package cl.etimo.conciliumdb.core;

import java.nio.file.Path;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Looks a password up first in the {@code <prefix>CREDENTIAL_<NAME>} environment variable ({@code
 * CDB_CREDENTIAL_<NAME>}, or {@code CDB_SOURCE_CREDENTIAL_<NAME>} for the source of another
 * environment; see {@link EnvironmentConfig#prefixFor}), then in the local secrets file of the
 * environment. Cleartext values found there are encrypted in place.
 */
public final class DefaultCredentialProvider implements CredentialProvider {

  private final String prefix;
  private final Map<String, String> env;
  private final Path secretsFile;
  private final Supplier<byte[]> key;
  private final Supplier<byte[]> newKey;
  private final Consumer<String> notice;

  /**
   * @param prefix {@link EnvironmentConfig#PREFIX} or {@link EnvironmentConfig#SOURCE_PREFIX}
   * @param key the existing master key, requested only to decrypt
   * @param newKey the master key, created if needed, requested only to encrypt cleartext values
   * @param notice receives a message naming the file when cleartext values were encrypted
   */
  public DefaultCredentialProvider(
      String prefix,
      Map<String, String> env,
      Path secretsFile,
      Supplier<byte[]> key,
      Supplier<byte[]> newKey,
      Consumer<String> notice) {
    this.prefix = prefix;
    this.env = env;
    this.secretsFile = secretsFile;
    this.key = key;
    this.newKey = newKey;
    this.notice = notice;
  }

  /** Name of the environment variable that overrides the secrets file for a credential. */
  public static String variableName(String prefix, String credential) {
    return prefix + "CREDENTIAL_" + credential;
  }

  @Override
  public String password(String credential) {
    String fromEnv = env.get(variableName(prefix, credential));
    if (fromEnv != null && !fromEnv.isEmpty()) {
      return fromEnv;
    }
    return SecretsFile.resolve(secretsFile, credential, key, newKey, notice);
  }
}
