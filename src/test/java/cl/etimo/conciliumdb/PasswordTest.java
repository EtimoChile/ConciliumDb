package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.DefaultPasswordProvider;
import cl.etimo.conciliumdb.core.EnvironmentConfig;
import cl.etimo.conciliumdb.core.EnvironmentConfig.DatabaseSettings;
import cl.etimo.conciliumdb.core.JdbcConnectionResolver;
import cl.etimo.conciliumdb.core.MasterKey;
import cl.etimo.conciliumdb.core.PasswordProvider;
import cl.etimo.conciliumdb.core.SecretCipher;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Contract: README.md > "Connections and secrets". */
class PasswordTest {

  private static final Map<String, String> NO_ENV = Map.of();

  @TempDir Path home;

  private final List<String> notices = new ArrayList<>();

  private Path secrets(String json) throws IOException {
    Path file = home.resolve(".conciliumdb").resolve("qa.secrets.json");
    Files.createDirectories(file.getParent());
    Files.writeString(file, json, StandardCharsets.UTF_8);
    return file;
  }

  private PasswordProvider provider(Map<String, String> env, Path secretsFile) {
    return new DefaultPasswordProvider(
        env,
        secretsFile,
        () -> MasterKey.load(env, home),
        () -> MasterKey.loadOrCreate(env, home),
        notices::add);
  }

  @Test
  void anExplicitlyEmptyPasswordVariableIsAnEmptyPassword() throws IOException {
    // Spec: README.md > Connections and secrets (CDB_<ENV>_<ALIAS>_PASSWORD first)
    // Given
    Path file = secrets("{\"CRM\": \"stale\"}");
    // When
    String password = provider(Map.of("CDB_QA_CRM_PASSWORD", ""), file).password("qa", "CRM", "u");
    // Then
    assertThat(password).isEmpty();
  }

  @Test
  void passwordComesFromTheVariableFirst() throws IOException {
    // Spec: README.md > Connections and secrets (CDB_<ENV>_<ALIAS>_PASSWORD)
    // Given
    Path file = secrets("{\"CRM\": \"from-file\"}");
    // When
    String password =
        provider(Map.of("CDB_QA_CRM_PASSWORD", "from-env"), file).password("qa", "CRM", "u");
    // Then
    assertThat(password).isEqualTo("from-env");
  }

  @Test
  void passwordVariableOfAnotherEnvironmentIsNotUsed() throws IOException {
    // Spec: README.md > Environment configuration (environment variables)
    // Given
    Path file = secrets("{\"CRM\": \"from-file\"}");
    Map<String, String> env =
        Map.of("CDB_DEV_CRM_PASSWORD", "dev", "CDB_CREDENTIAL_CRM", "retired");
    // When
    String password = provider(env, file).password("qa", "CRM", "u");
    // Then
    assertThat(password).isEqualTo("from-file");
  }

  @Test
  void cleartextSecretIsUsedAndTheFileEncryptedOnTheFly() throws IOException {
    // Spec: README.md > Local secrets (encrypted on the fly)
    // Given
    Path file = secrets("{\"CRM\": \"hunter2\", \"GL\": \"other\"}");
    // When
    String password = provider(NO_ENV, file).password("qa", "CRM", "u");
    // Then
    assertThat(password).isEqualTo("hunter2");
    assertThat(Files.readString(file))
        .doesNotContain("hunter2")
        .doesNotContain("other")
        .contains(SecretCipher.PREFIX);
    assertThat(notices).singleElement().asString().contains(file.toString());
    assertThat(provider(NO_ENV, file).password("qa", "GL", "u")).isEqualTo("other");
  }

  @Test
  void missingPasswordFailsNamingTheAliasButNoPassword() throws IOException {
    // Spec: README.md > Connections and secrets
    // Given
    Path file = secrets("{\"CRM\": \"hunter2\"}");
    // Then
    assertThatThrownBy(() -> provider(NO_ENV, file).password("qa", "GL", "u"))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("No password for 'GL'")
        .hasMessageNotContaining("hunter2");
  }

  @Test
  void encryptedSecretWithoutAMasterKeyFails() throws IOException {
    // Spec: README.md > Local secrets
    // Given
    Path file = secrets("{\"CRM\": \"" + SecretCipher.encrypt("hunter2", new byte[32]) + "\"}");
    // Then
    assertThatThrownBy(() -> provider(NO_ENV, file).password("qa", "CRM", "u"))
        .hasMessageContaining("No master key");
    assertThat(MasterKey.keyPath(home)).doesNotExist();
  }

  @Test
  void resolverConnectsWithTheSettingsAndThePassword() throws SQLException {
    // Spec: README.md > Connections and secrets
    // Given
    EnvironmentConfig env = h2Environment("jdbc:h2:mem:password_ok;DB_CLOSE_DELAY=-1");
    List<String> asked = new ArrayList<>();
    PasswordProvider passwords =
        (environment, alias, username) -> {
          asked.add(environment + " " + alias + " " + username);
          return "pw";
        };
    // When
    try (Connection connection = new JdbcConnectionResolver(env, passwords).resolve("CRM")) {
      // Then
      assertThat(connection.isValid(1)).isTrue();
      assertThat(asked).containsExactly("qa CRM secret_user");
    }
  }

  @Test
  void connectionFailureNamesTheAliasButNeverTheUrlUserOrPassword() throws SQLException {
    // Spec: README.md > Connections and secrets (nothing secret in errors)
    // Given
    String url = "jdbc:h2:mem:password_bad;DB_CLOSE_DELAY=-1";
    try (Connection created =
        new JdbcConnectionResolver(h2Environment(url), (e, a, u) -> "right").resolve("CRM")) {
      assertThat(created).isNotNull();
      JdbcConnectionResolver wrong =
          new JdbcConnectionResolver(h2Environment(url), (e, a, u) -> "wrong-password");
      // Then
      assertThatThrownBy(() -> wrong.resolve("CRM"))
          .isInstanceOf(ConciliumDbException.class)
          .hasMessageContaining("database 'CRM' of environment 'qa'")
          .hasMessageNotContaining("password_bad")
          .hasMessageNotContaining("secret_user")
          .hasMessageNotContaining("wrong-password");
    }
  }

  @Test
  void resolverRejectsUrlsThatAreNotJdbc() {
    // Spec: README.md > Connections and secrets
    // Given
    EnvironmentConfig env = h2Environment("h2:mem:x");
    // Then
    assertThatThrownBy(() -> new JdbcConnectionResolver(env, (e, a, u) -> "pw").resolve("CRM"))
        .hasMessageContaining("must start with 'jdbc:'");
  }

  @Test
  void resolverFailsForAnAliasThatIsNotDefined() {
    // Spec: README.md > Connections and secrets
    // Given
    EnvironmentConfig env = h2Environment("jdbc:h2:mem:x");
    // Then
    assertThatThrownBy(() -> new JdbcConnectionResolver(env, (e, a, u) -> "pw").resolve("GL"))
        .hasMessageContaining("Alias 'GL' is not defined in environment 'qa'");
  }

  private static EnvironmentConfig h2Environment(String url) {
    return new EnvironmentConfig(
        "qa", Map.of("CRM", new DatabaseSettings("oracle", url, "secret_user")), false);
  }
}
