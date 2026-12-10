package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.ConfigLayout;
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

  private EnvironmentConfig qa(Map<String, String> env, String... aliases) {
    return EnvironmentConfig.load(dir.resolve("qa.yml"), "qa", List.of(aliases), env);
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
  void environmentReadsTheSettingsOfEachAlias() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA);
    // When
    EnvironmentConfig env = qa(NO_ENV, "CRM");
    // Then
    assertThat(env.database("CRM").engine()).isEqualTo("postgresql");
    assertThat(env.database("CRM").username()).isEqualTo("sync_user");
    assertThat(env.protectedEnvironment()).isFalse();
  }

  @Test
  void environmentVariablesOverrideTheFile() throws IOException {
    // Spec: README.md > Environment configuration (environment variables)
    // Given
    write("qa.yml", QA);
    // When
    EnvironmentConfig env = qa(Map.of("CDB_QA_CRM_URL", "jdbc:postgresql://other/crm"), "CRM");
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
                "CDB_QA_GL_ENGINE", "oracle",
                "CDB_QA_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
                "CDB_QA_GL_USER", "u"),
            "GL");
    // Then
    assertThat(env.database("GL").engine()).isEqualTo("oracle");
  }

  @Test
  void eachEnvironmentReadsOnlyItsOwnVariables() {
    // Spec: README.md > Environment configuration (environment variables)
    // Given: one alias in two environments
    Map<String, String> vars =
        Map.of(
            "CDB_QA_CRM_ENGINE", "oracle",
            "CDB_QA_CRM_URL", "jdbc:oracle:thin:@//target:1521/S",
            "CDB_QA_CRM_USER", "target_user",
            "CDB_DEV_CRM_ENGINE", "postgresql",
            "CDB_DEV_CRM_URL", "jdbc:postgresql://source/crm",
            "CDB_DEV_CRM_USER", "source_user");
    // When
    EnvironmentConfig source =
        EnvironmentConfig.load(dir.resolve("dev.yml"), "dev", List.of("CRM"), vars);
    EnvironmentConfig target = qa(vars, "CRM");
    // Then
    assertThat(source.database("CRM").jdbcUrl()).isEqualTo("jdbc:postgresql://source/crm");
    assertThat(target.database("CRM").jdbcUrl()).isEqualTo("jdbc:oracle:thin:@//target:1521/S");
  }

  @Test
  void variablesWithoutAnEnvironmentNameAreNotRead() throws IOException {
    // Spec: README.md > Environment configuration (environment variables)
    // Given
    write("qa.yml", QA);
    // When
    EnvironmentConfig env = qa(Map.of("CDB_CRM_URL", "jdbc:postgresql://other/crm"), "CRM");
    // Then
    assertThat(env.database("CRM").jdbcUrl()).isEqualTo("jdbc:postgresql://qa-crm:5432/crm");
  }

  @Test
  void environmentNamesAreLowerCaseLettersAndDigits() {
    // Spec: README.md > Environment configuration (names)
    // Then
    assertThat(ConfigLayout.of("qa2", dir, dir).environment()).isEqualTo("qa2");
    for (String name : List.of("QA", "qa_cl", "qa-cl", "2qa", "")) {
      assertThatThrownBy(() -> ConfigLayout.of(name, dir, dir))
          .hasMessageContaining("Invalid environment name");
    }
  }

  @Test
  void protectedComesFromTheFile() throws IOException {
    // Spec: README.md > Protected environments
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: true\n"));
    // Then
    assertThat(qa(NO_ENV, "CRM").protectedEnvironment()).isTrue();
  }

  @Test
  void protectedVariableProtectsButNeverUnprotectsAFile() throws IOException {
    // Spec: README.md > Protected environments (CDB_<ENV>_PROTECTED)
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: true\n"));
    // When
    EnvironmentConfig withFalse = qa(Map.of("CDB_QA_PROTECTED", "false"), "CRM");
    // Then
    assertThat(withFalse.protectedEnvironment()).isTrue();
  }

  @Test
  void protectedVariableProtectsAnEnvironmentWithoutFile() {
    // Spec: README.md > Protected environments (CDB_<ENV>_PROTECTED)
    // When
    EnvironmentConfig env =
        qa(
            Map.of(
                "CDB_QA_PROTECTED", "true",
                "CDB_QA_GL_ENGINE", "oracle",
                "CDB_QA_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
                "CDB_QA_GL_USER", "u"),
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
    assertThatThrownBy(() -> qa(Map.of("CDB_QA_PROTECTED", "yes"), "CRM"))
        .hasMessageContaining("CDB_QA_PROTECTED must be 'true' or 'false'");
  }

  @Test
  void protectedVariableSetButEmptyFailsInsteadOfDisablingTheGuard() {
    // Spec: README.md > Protected environments
    // Given: an environment that comes entirely from variables
    Map<String, String> vars =
        Map.of(
            "CDB_QA_PROTECTED", "",
            "CDB_QA_GL_ENGINE", "oracle",
            "CDB_QA_GL_URL", "jdbc:oracle:thin:@//h:1521/S",
            "CDB_QA_GL_USER", "u");
    // Then
    assertThatThrownBy(() -> qa(vars, "GL"))
        .hasMessageContaining("CDB_QA_PROTECTED must be 'true' or 'false'");
  }

  @Test
  void protectedVariableOfAnotherEnvironmentDoesNotProtect() throws IOException {
    // Spec: README.md > Protected environments (CDB_<ENV>_PROTECTED)
    // Given
    write("qa.yml", QA);
    // Then
    assertThat(qa(Map.of("CDB_PROD_PROTECTED", "true"), "CRM").protectedEnvironment()).isFalse();
  }

  @Test
  void retiredProtectedVariableFailsInsteadOfBeingIgnored() throws IOException {
    // Spec: README.md > Protected environments (CDB_PROTECTED is refused)
    // Given
    write("qa.yml", QA);
    // Then
    assertThatThrownBy(() -> qa(Map.of("CDB_PROTECTED", "true"), "CRM"))
        .hasMessageContaining("CDB_PROTECTED is not read")
        .hasMessageContaining("CDB_QA_PROTECTED");
  }

  @Test
  void protectedMustBeABoolean() throws IOException {
    // Spec: README.md > Protected environments
    // Given
    write("qa.yml", QA.replace("environment: qa\n", "environment: qa\nprotected: yes-please\n"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM"))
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
      assertThatThrownBy(() -> qa(NO_ENV, "CRM"))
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
    assertThatThrownBy(() -> qa(NO_ENV, "CRM")).hasMessageContaining("declares environment 'prod'");
  }

  @Test
  void environmentRejectsLowerCaseAliases() throws IOException {
    // Spec: README.md > Environment configuration (names)
    // Given
    write("qa.yml", QA.replace("  CRM:", "  crm:"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM"))
        .hasMessageContaining("Invalid database alias 'crm'");
  }

  @Test
  void environmentRejectsACredentialFieldInsteadOfIgnoringIt() throws IOException {
    // Spec: README.md > Environment configuration (no credential field)
    // Given
    write("qa.yml", QA + "    credential: CRM_SECRET\n");
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM"))
        .hasMessageContaining("'credential' of database 'CRM'")
        .hasMessageContaining("looked up by the alias");
  }

  @Test
  void environmentFailsNamingTheMissingVariableWhenAnAliasIsUndefined() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA);
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM", "GL"))
        .hasMessageContaining("'GL' is not fully defined")
        .hasMessageContaining("CDB_QA_GL_ENGINE");
  }

  @Test
  void environmentRejectsUnsupportedEngines() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", QA.replace("engine: postgresql", "engine: mysql"));
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM")).hasMessageContaining("Unsupported engine 'mysql'");
  }

  @Test
  void databaseSettingsNeverPrintTheUrlOrTheUser() throws IOException {
    // Spec: README.md > Connections and secrets (nothing secret in logs)
    // Given
    write("qa.yml", QA);
    // When
    String printed = qa(NO_ENV, "CRM").toString();
    // Then
    assertThat(printed).doesNotContain("qa-crm").doesNotContain("sync_user");
  }

  @Test
  void environmentFailsOnMalformedYamlWithoutEchoingIt() throws IOException {
    // Spec: README.md > Environment configuration
    // Given
    write("qa.yml", "version: 1\nenvironment: [qa\npassword: hunter2\n");
    // Then
    assertThatThrownBy(() -> qa(NO_ENV, "CRM")).hasMessageNotContaining("hunter2");
  }
}
