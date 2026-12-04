package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.CredentialProvider;
import cl.etimo.conciliumdb.core.DefaultCredentialProvider;
import cl.etimo.conciliumdb.core.EnvironmentConfig;
import cl.etimo.conciliumdb.core.EnvironmentConfig.DatabaseSettings;
import cl.etimo.conciliumdb.core.JdbcConnectionResolver;
import cl.etimo.conciliumdb.core.MasterKey;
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
class CredentialTest {

  private static final Map<String, String> NO_ENV = Map.of();

  @TempDir Path home;

  private final List<String> notices = new ArrayList<>();

  private Path secrets(String json) throws IOException {
    Path file = home.resolve(".conciliumdb").resolve("qa.secrets.json");
    Files.createDirectories(file.getParent());
    Files.writeString(file, json, StandardCharsets.UTF_8);
    return file;
  }

  private CredentialProvider provider(String prefix, Map<String, String> env, Path secretsFile) {
    return new DefaultCredentialProvider(
        prefix,
        env,
        secretsFile,
        () -> MasterKey.load(env, home),
        () -> MasterKey.loadOrCreate(env, home),
        notices::add);
  }

  @Test
  void anExplicitlyEmptyCredentialVariableIsAnEmptyPassword() throws IOException {
    // Spec: README.md > Connections and secrets (CDB_CREDENTIAL_<NAME> first)
    // Given
    Path file = secrets("{\"CRM\": \"stale\"}");
    // When
    String password =
        provider(EnvironmentConfig.PREFIX, Map.of("CDB_CREDENTIAL_CRM", ""), file).password("CRM");
    // Then
    assertThat(password).isEmpty();
  }

  @Test
  void passwordComesFromTheCredentialVariableFirst() throws IOException {
    // Spec: README.md > Connections and secrets (CDB_CREDENTIAL_<NAME>)
    // Given
    Path file = secrets("{\"CRM\": \"from-file\"}");
    // When
    String password =
        provider(EnvironmentConfig.PREFIX, Map.of("CDB_CREDENTIAL_CRM", "from-env"), file)
            .password("CRM");
    // Then
    assertThat(password).isEqualTo("from-env");
  }

  @Test
  void sourceOfAnotherEnvironmentReadsOnlyTheSourceCredentialVariable() throws IOException {
    // Spec: README.md > Environment configuration (CDB_SOURCE_CREDENTIAL_<NAME>)
    // Given
    Path file = secrets("{\"CRM\": \"from-file\"}");
    Map<String, String> env =
        Map.of("CDB_CREDENTIAL_CRM", "target", "CDB_SOURCE_CREDENTIAL_CRM", "source");
    // When
    String source = provider(EnvironmentConfig.SOURCE_PREFIX, env, file).password("CRM");
    // Then
    assertThat(source).isEqualTo("source");
  }

  @Test
  void cleartextSecretIsUsedAndTheFileEncryptedOnTheFly() throws IOException {
    // Spec: README.md > Local secrets (encrypted on the fly)
    // Given
    Path file = secrets("{\"CRM\": \"hunter2\", \"GL\": \"other\"}");
    // When
    String password = provider(EnvironmentConfig.PREFIX, NO_ENV, file).password("CRM");
    // Then
    assertThat(password).isEqualTo("hunter2");
    assertThat(Files.readString(file))
        .doesNotContain("hunter2")
        .doesNotContain("other")
        .contains(SecretCipher.PREFIX);
    assertThat(notices).singleElement().asString().contains(file.toString());
    assertThat(provider(EnvironmentConfig.PREFIX, NO_ENV, file).password("GL")).isEqualTo("other");
  }

  @Test
  void missingCredentialFailsNamingItButNoPassword() throws IOException {
    // Spec: README.md > Connections and secrets
    // Given
    Path file = secrets("{\"CRM\": \"hunter2\"}");
    // Then
    assertThatThrownBy(() -> provider(EnvironmentConfig.PREFIX, NO_ENV, file).password("GL"))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("Credential 'GL' not found")
        .hasMessageNotContaining("hunter2");
  }

  @Test
  void encryptedSecretWithoutAMasterKeyFails() throws IOException {
    // Spec: README.md > Local secrets
    // Given
    Path file = secrets("{\"CRM\": \"" + SecretCipher.encrypt("hunter2", new byte[32]) + "\"}");
    // Then
    assertThatThrownBy(() -> provider(EnvironmentConfig.PREFIX, NO_ENV, file).password("CRM"))
        .hasMessageContaining("No master key");
    assertThat(MasterKey.keyPath(home)).doesNotExist();
  }

  @Test
  void resolverConnectsWithTheSettingsAndThePassword() throws SQLException {
    // Spec: README.md > Connections and secrets
    // Given
    EnvironmentConfig env = h2Environment("jdbc:h2:mem:credential_ok;DB_CLOSE_DELAY=-1");
    // When
    try (Connection connection =
        new JdbcConnectionResolver(env, credential -> "pw").resolve("CRM")) {
      // Then
      assertThat(connection.isValid(1)).isTrue();
    }
  }

  @Test
  void connectionFailureNamesTheAliasButNeverTheUrlUserOrPassword() throws SQLException {
    // Spec: README.md > Connections and secrets (nothing secret in errors)
    // Given
    String url = "jdbc:h2:mem:credential_bad;DB_CLOSE_DELAY=-1";
    try (Connection created =
        new JdbcConnectionResolver(h2Environment(url), credential -> "right").resolve("CRM")) {
      assertThat(created).isNotNull();
      JdbcConnectionResolver wrong =
          new JdbcConnectionResolver(h2Environment(url), credential -> "wrong-password");
      // Then
      assertThatThrownBy(() -> wrong.resolve("CRM"))
          .isInstanceOf(ConciliumDbException.class)
          .hasMessageContaining("database 'CRM' of environment 'qa'")
          .hasMessageNotContaining("credential_bad")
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
    assertThatThrownBy(() -> new JdbcConnectionResolver(env, c -> "pw").resolve("CRM"))
        .hasMessageContaining("must start with 'jdbc:'");
  }

  @Test
  void resolverFailsForAnAliasThatIsNotDefined() {
    // Spec: README.md > Connections and secrets
    // Given
    EnvironmentConfig env = h2Environment("jdbc:h2:mem:x");
    // Then
    assertThatThrownBy(() -> new JdbcConnectionResolver(env, c -> "pw").resolve("GL"))
        .hasMessageContaining("Alias 'GL' is not defined in environment 'qa'");
  }

  private static EnvironmentConfig h2Environment(String url) {
    return new EnvironmentConfig(
        "qa", Map.of("CRM", new DatabaseSettings("oracle", url, "secret_user", "CRM")), false);
  }
}
