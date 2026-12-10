package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.EnvironmentConfig;
import cl.etimo.conciliumdb.core.JobConfig;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Contract: README.md > "Job configuration" and "Environment configuration". */
class ConfigurationTest {

  private static final Map<String, String> NO_ENV = Map.of();
  private static final String QA =
      """
      version: 1
      environment: qa
      databases:
        CRM:
          engine: postgresql
          jdbcUrl: "jdbc:postgresql://qa-crm:5432/crm"
          username: "sync_user"
      """;

  @TempDir Path dir;

  private Path write(String name, String content) throws IOException {
    Path file = dir.resolve(name);
    Files.createDirectories(file.getParent());
    Files.writeString(file, content, StandardCharsets.UTF_8);
    return file;
  }

  private Path job(String jobYml, String... tablesFiles) throws IOException {
    write("job/" + JobConfig.FILE, jobYml);
    for (String tables : tablesFiles) {
      write("job/" + tables, "tables: []\n");
    }
    return dir.resolve("job");
  }

  private EnvironmentConfig qa(Map<String, String> env, String prefix, String... aliases) {
    return EnvironmentConfig.load(dir.resolve("qa.yml"), "qa", List.of(aliases), env, prefix);
  }

  // ---- Job files ----

  @Test
  void jobLoadsTransfersInOrderWithConventionalFileNames() throws IOException {
    // Spec: README.md > Job configuration
    // Given
    Path jobDir =
        job(
            """
            version: 1
            transfers:
              - source: GL
                target: GL_COPY
              - source: CRM
                target: CRM
            """,
            "GL.GL_COPY.tables.yml",
            "CRM.CRM.tables.yml");
    // When
    JobConfig job = JobConfig.load(jobDir);
    // Then
    assertThat(job.transfers())
        .extracting(JobConfig.Transfer::label)
        .containsExactly("GL -> GL_COPY", "CRM -> CRM");
    assertThat(job.transfers().get(0).preSql().getFileName()).hasToString("GL.GL_COPY.pre.sql");
    assertThat(job.sourceAliases()).containsExactly("GL", "CRM");
    assertThat(job.targetAliases()).containsExactly("GL_COPY", "CRM");
  }

  @Test
  void jobFailsWhenATablesFileIsMissing() throws IOException {
    // Spec: README.md > Job configuration (a missing tables file fails the job)
    // Given
    Path jobDir = job("version: 1\ntransfers:\n  - source: CRM\n    target: CRM\n");
    // Then
    assertThatThrownBy(() -> JobConfig.load(jobDir))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("Tables file not found")
        .hasMessageContaining("transfer 1, CRM -> CRM");
  }

  @Test
  void jobRejectsAliasesWithDotsOrLowerCase() throws IOException {
    // Spec: README.md > Job configuration (aliases cannot contain '.')
    // Given
    Path dotted = job("version: 1\ntransfers:\n  - source: CRM.X\n    target: CRM\n");
    // Then
    assertThatThrownBy(() -> JobConfig.load(dotted)).hasMessageContaining("Invalid source alias");
    Path lower = job("version: 1\ntransfers:\n  - source: CRM\n    target: crm\n");
    assertThatThrownBy(() -> JobConfig.load(lower)).hasMessageContaining("Invalid target alias");
  }

  @Test
  void jobRequiresVersionAndNonEmptyTransfers() throws IOException {
    // Spec: README.md > Job configuration
    // Then
    Path noVersion = job("transfers:\n  - source: CRM\n    target: CRM\n", "CRM.CRM.tables.yml");
    assertThatThrownBy(() -> JobConfig.load(noVersion)).hasMessageContaining("'version'");
    Path empty = job("version: 1\ntransfers: []\n");
    assertThatThrownBy(() -> JobConfig.load(empty)).hasMessageContaining("non-empty list");
  }

  @Test
  void jobWithTheOldStepsKeyIsRefusedNamingTheNewOne() throws IOException {
    // Spec: README.md > Job configuration; DEC-029
    // Given
    Path jobDir =
        job("version: 1\nsteps:\n  - source: CRM\n    target: CRM\n", "CRM.CRM.tables.yml");
    // Then
    assertThatThrownBy(() -> JobConfig.load(jobDir))
        .hasMessageContaining("'steps'")
        .hasMessageContaining("'transfers'");
  }

  @Test
  void jobFailsWhenTheDirectoryDoesNotExist() {
    // Spec: README.md > Job configuration (a job is a directory)
    // Then
    assertThatThrownBy(() -> JobConfig.load(dir.resolve("missing")))
        .hasMessageContaining("Job directory not found");
  }

  @Test
  void jobFailsOnMalformedYamlWithoutEchoingIt() throws IOException {
    // Spec: README.md > Job configuration
    // Given
    Path jobDir = job("version: 1\ntransfers: [secret-token\n");
    // Then
    assertThatThrownBy(() -> JobConfig.load(jobDir))
        .hasMessageContaining("valid YAML mapping")
        .hasMessageNotContaining("secret-token");
  }

  @Test
  void jobRejectsDuplicateKeys() throws IOException {
    // Spec: README.md > Job configuration
    // Given
    Path jobDir = job("version: 1\nversion: 1\ntransfers: []\n");
    // Then
    assertThatThrownBy(() -> JobConfig.load(jobDir)).isInstanceOf(ConciliumDbException.class);
  }

  // ---- Environment configuration ----

  @Test
  void environmentReadsSettingsAndDefaultsTheCredentialToTheAlias() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA);
    // When
    EnvironmentConfig env = qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM");
    // Then
    assertThat(env.database("CRM").engine()).isEqualTo("postgresql");
    assertThat(env.database("CRM").credential()).isEqualTo("CRM");
    assertThat(env.protectedEnvironment()).isFalse();
  }

  @Test
  void environmentVariablesOverrideTheFile() throws IOException {
    // Spec: README.md > Environment configuration (environment variables)
    // Given
    write("qa.yml", QA);
    // When
    EnvironmentConfig env =
        qa(Map.of("CDB_CRM_URL", "jdbc:postgresql://other/crm"), EnvironmentConfig.PREFIX, "CRM");
    // Then
    assertThat(env.database("CRM").jdbcUrl()).isEqualTo("jdbc:postgresql://other/crm");
  }

  @Test
  void environmentCanComeEntirelyFromVariablesWithoutAFile() {
    // Spec: README.md > Environment configuration (environment variables)
    // When
    EnvironmentConfig env =
        qa(
            Map.of(
                "CDB_GL_ENGINE", "oracle",
                "CDB_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
                "CDB_GL_USER", "u"),
            EnvironmentConfig.PREFIX,
            "GL");
    // Then
    assertThat(env.database("GL").engine()).isEqualTo("oracle");
  }

  @Test
  void sourceOfAnotherEnvironmentReadsOnlySourcePrefixedVariables() {
    // Spec: README.md > Environment configuration (CDB_SOURCE_*)
    // Given
    String prefix = EnvironmentConfig.prefixFor(true, "dev", "qa");
    Map<String, String> vars =
        Map.of(
            "CDB_CRM_ENGINE", "oracle",
            "CDB_CRM_URL", "jdbc:oracle:thin:@//target:1521/S",
            "CDB_CRM_USER", "target_user",
            "CDB_SOURCE_CRM_ENGINE", "postgresql",
            "CDB_SOURCE_CRM_URL", "jdbc:postgresql://source/crm",
            "CDB_SOURCE_CRM_USER", "source_user");
    // When
    EnvironmentConfig source =
        EnvironmentConfig.load(dir.resolve("dev.yml"), "dev", List.of("CRM"), vars, prefix);
    EnvironmentConfig target = qa(vars, EnvironmentConfig.prefixFor(false, "dev", "qa"), "CRM");
    // Then
    assertThat(prefix).isEqualTo(EnvironmentConfig.SOURCE_PREFIX);
    assertThat(source.database("CRM").jdbcUrl()).isEqualTo("jdbc:postgresql://source/crm");
    assertThat(target.database("CRM").jdbcUrl()).isEqualTo("jdbc:oracle:thin:@//target:1521/S");
  }

  @Test
  void sourceOfTheSameEnvironmentUsesThePlainPrefix() {
    // Spec: README.md > Environment configuration
    // Then
    assertThat(EnvironmentConfig.prefixFor(true, "qa", "qa")).isEqualTo(EnvironmentConfig.PREFIX);
  }

  @Test
  void protectedComesFromTheFile() throws IOException {
    // Spec: README.md > Protected environments
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: true\n"));
    // Then
    assertThat(qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM").protectedEnvironment()).isTrue();
  }

  @Test
  void protectedVariableProtectsButNeverUnprotectsAFile() throws IOException {
    // Spec: README.md > Protected environments (CDB_PROTECTED)
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: true\n"));
    // When
    EnvironmentConfig withFalse =
        qa(Map.of("CDB_PROTECTED", "false"), EnvironmentConfig.PREFIX, "CRM");
    // Then
    assertThat(withFalse.protectedEnvironment()).isTrue();
  }

  @Test
  void protectedVariableProtectsAnEnvironmentWithoutFile() {
    // Spec: README.md > Protected environments (CDB_PROTECTED)
    // When
    EnvironmentConfig env =
        qa(
            Map.of(
                "CDB_PROTECTED", "true",
                "CDB_GL_ENGINE", "oracle",
                "CDB_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
                "CDB_GL_USER", "u"),
            EnvironmentConfig.PREFIX,
            "GL");
    // Then
    assertThat(env.protectedEnvironment()).isTrue();
  }

  @Test
  void protectedVariableRejectsValuesOtherThanTrueOrFalse() throws IOException {
    // Spec: README.md > Protected environments
    // Given
    write("qa.yml", QA);
    // Then
    assertThatThrownBy(() -> qa(Map.of("CDB_PROTECTED", "yes"), EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("CDB_PROTECTED must be 'true' or 'false'");
  }

  @Test
  void protectedVariableSetButEmptyFailsInsteadOfDisablingTheGuard() {
    // Spec: README.md > Protected environments
    // Given: an environment that comes entirely from variables
    Map<String, String> vars =
        Map.of(
            "CDB_PROTECTED", "",
            "CDB_GL_ENGINE", "oracle",
            "CDB_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
            "CDB_GL_USER", "u");
    // Then
    assertThatThrownBy(() -> qa(vars, EnvironmentConfig.PREFIX, "GL"))
        .hasMessageContaining("CDB_PROTECTED must be 'true' or 'false'");
  }

  @Test
  void protectedMustBeABoolean() throws IOException {
    // Spec: README.md > Protected environments
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: yes-please\n"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("'protected'")
        .hasMessageContaining("true or false");
  }

  @Test
  void protectedWithoutAValueFailsInsteadOfDisablingTheGuard() throws IOException {
    // Spec: README.md > Protected environments
    for (String declaration : List.of("protected:\n", "protected: null\n", "protected: ~\n")) {
      // Given
      write("qa.yml", QA.replace("environment: qa\n", "environment: qa\n" + declaration));
      // Then
      assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
          .hasMessageContaining("'protected'")
          .hasMessageContaining("true or false");
    }
  }

  @Test
  void environmentFailsWhenTheFileDeclaresAnotherEnvironment() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA.replace("environment: qa", "environment: prod"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("declares environment 'prod'");
  }

  @Test
  void environmentRejectsLowerCaseAliasesAndCredentials() throws IOException {
    // Spec: README.md > Environment configuration (names)
    // Given
    write("qa.yml", QA.replace("  CRM:", "  crm:"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("Invalid database alias 'crm'");
    write("qa.yml", QA + "    credential: crm_secret\n");
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("Invalid credential name 'crm_secret'");
  }

  @Test
  void environmentFailsNamingTheMissingVariableWhenAnAliasIsUndefined() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA);
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM", "GL"))
        .hasMessageContaining("'GL' is not fully defined")
        .hasMessageContaining("CDB_GL_ENGINE");
  }

  @Test
  void environmentRejectsUnsupportedEngines() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA.replace("engine: postgresql", "engine: mysql"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageContaining("Unsupported engine 'mysql'");
  }

  @Test
  void databaseSettingsNeverPrintTheUrlOrTheUser() throws IOException {
    // Spec: README.md > Connections and secrets (nothing secret in logs)
    // Given
    write("qa.yml", QA);
    // When
    String printed = qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM").toString();
    // Then
    assertThat(printed).doesNotContain("qa-crm").doesNotContain("sync_user");
  }

  @Test
  void environmentFailsOnMalformedYamlWithoutEchoingIt() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", "version: 1\nenvironment: [qa\npassword: hunter2\n");
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, EnvironmentConfig.PREFIX, "CRM"))
        .hasMessageNotContaining("hunter2");
  }
}
