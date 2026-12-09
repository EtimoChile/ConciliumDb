package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.core.EnvironmentConfig;
import cl.etimo.conciliumdb.core.JobConfig;
import cl.etimo.conciliumdb.core.MasterKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Contract: README.md > "Initialization" (cdb-init). */
class ProjectInitializationTest {

  private static final Map<String, String> NO_ENV = Map.of();

  @TempDir Path home;
  @TempDir Path work;

  @AfterEach
  void renameTheJobBeforeCleanup() throws IOException {
    // Windows can refuse to delete freshly written job files; renaming them first avoids it
    Path jobs = work.resolve("jobs");
    if (Files.exists(jobs)) {
      Files.move(jobs, work.resolve("jobs-done"), StandardCopyOption.ATOMIC_MOVE);
    }
  }

  private Path job() {
    return work.resolve("jobs").resolve("crm-to-qa");
  }

  private Path config() {
    return home.resolve(".conciliumdb");
  }

  private CliRun init(String... pairsAndOptions) {
    String[] base = {"--job", job().toString(), "--environment", "qa"};
    String[] args = new String[base.length + pairsAndOptions.length];
    System.arraycopy(base, 0, args, 0, base.length);
    System.arraycopy(pairsAndOptions, 0, args, base.length, pairsAndOptions.length);
    return CliRun.init(NO_ENV, home, args);
  }

  private static String read(Path file) throws IOException {
    return Files.readString(file, StandardCharsets.UTF_8);
  }

  @Test
  void initCreatesAJobThatLoadsWithOneTransferPerPair() {
    // Spec: README.md > Initialization
    // When
    CliRun run = init("--pair", "CRM:CRM", "--pair", "GL:GL_COPY");
    // Then
    assertThat(run.exitCode()).isZero();
    JobConfig job = JobConfig.load(job());
    assertThat(job.name()).isEqualTo("crm-to-qa");
    assertThat(job.transfers())
        .extracting(JobConfig.Transfer::label)
        .containsExactly("CRM -> CRM", "GL -> GL_COPY");
  }

  @Test
  void initCreatesTablesTemplateAndEmptyHooksPerPair() throws IOException {
    // Spec: README.md > Initialization
    // When
    init("--pair", "CRM:CRM_COPY");
    // Then
    assertThat(read(job().resolve("CRM.CRM_COPY.tables.yml")))
        .contains("source:")
        .contains("target:")
        .contains("schema: SCHEMA_NAME")
        .contains("name: TABLE_NAME");
    assertThat(read(job().resolve("CRM.CRM_COPY.pre.sql"))).isEmpty();
    assertThat(read(job().resolve("CRM.CRM_COPY.post.sql"))).isEmpty();
  }

  @Test
  void initCreatesEnvironmentFileWithBothAliasesAndEmptySecrets() throws IOException {
    // Spec: README.md > Initialization
    // When
    init("--pair", "CRM:CRM_COPY");
    // Then
    EnvironmentConfig env =
        EnvironmentConfig.load(
            config().resolve("qa.yml"),
            "qa",
            List.of("CRM", "CRM_COPY"),
            NO_ENV,
            EnvironmentConfig.PREFIX);
    assertThat(env.database("CRM").engine()).isEqualTo("oracle");
    assertThat(env.database("CRM_COPY").jdbcUrl()).startsWith("jdbc:oracle:");
    assertThat(read(config().resolve("qa.secrets.json")))
        .contains("\"CRM\" : \"\"")
        .contains("\"CRM_COPY\" : \"\"");
  }

  @Test
  void initWritesEnginesOfAQualifiedPairToEachSide() {
    // Spec: README.md > Initialization (ENGINE:SOURCE:ENGINE:TARGET)
    // When
    CliRun run = init("--pair", "oracle:GL:postgresql:GL_COPY");
    // Then
    assertThat(run.exitCode()).isZero();
    EnvironmentConfig env =
        EnvironmentConfig.load(
            config().resolve("qa.yml"),
            "qa",
            List.of("GL", "GL_COPY"),
            NO_ENV,
            EnvironmentConfig.PREFIX);
    assertThat(env.database("GL").engine()).isEqualTo("oracle");
    assertThat(env.database("GL_COPY").engine()).isEqualTo("postgresql");
    assertThat(env.database("GL_COPY").jdbcUrl()).startsWith("jdbc:postgresql:");
  }

  @Test
  void initWritesSourceAliasesToTheSourceEnvironment() throws IOException {
    // Spec: README.md > Initialization (--source-environment)
    // When
    CliRun run = init("--pair", "CRM:CRM_COPY", "--source-environment", "dev");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(read(config().resolve("dev.yml"))).contains("CRM:").doesNotContain("CRM_COPY");
    assertThat(read(config().resolve("qa.yml"))).contains("CRM_COPY:");
    assertThat(read(config().resolve("dev.secrets.json"))).contains("\"CRM\"");
    assertThat(read(config().resolve("qa.secrets.json"))).contains("\"CRM_COPY\"");
  }

  @Test
  void initUpperCasesAliasesAndLowerCasesEngines() throws IOException {
    // Spec: README.md > Initialization
    // When
    CliRun run = init("--pair", "ORACLE:crm:PostgreSQL:crm", "--source-environment", "dev");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(JobConfig.load(job()).transfers())
        .extracting(JobConfig.Transfer::label)
        .containsExactly("CRM -> CRM");
    assertThat(read(config().resolve("dev.yml"))).contains("engine: oracle");
    assertThat(read(config().resolve("qa.yml"))).contains("engine: postgresql");
  }

  @Test
  void initLetsAGivenEngineWinOverAnUnspecifiedOneForTheSameAlias() throws IOException {
    // Spec: README.md > Initialization
    // When
    CliRun run = init("--pair", "CRM:CRM", "--pair", "postgresql:CRM:postgresql:CRM_COPY");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(read(config().resolve("qa.yml"))).doesNotContain("engine: oracle");
  }

  @Test
  void initFailsWhenOneAliasOfOneEnvironmentGetsTwoEnginesAndWritesNothing() {
    // Spec: README.md > Initialization
    // When
    CliRun run =
        init("--pair", "oracle:CRM:postgresql:CRM_COPY", "--pair", "postgresql:CRM:oracle:X");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("CRM").contains("two engines");
    assertThat(job()).doesNotExist();
    assertThat(config().resolve("qa.yml")).doesNotExist();
    assertThat(MasterKey.keyPath(home)).doesNotExist();
  }

  @Test
  void initIsCumulativeAndNeverModifiesExistingEntries() throws IOException {
    // Spec: README.md > Initialization (cumulative, never overwrites)
    // Given
    init("--pair", "CRM:CRM");
    Path env = config().resolve("qa.yml");
    Files.writeString(
        env,
        read(env)
            .replace("jdbc:oracle:thin:@//HOST:1521/SERVICE", "jdbc:oracle:thin:@//qa:1521/X"));
    Path tables = job().resolve("CRM.CRM.tables.yml");
    Files.writeString(tables, "edited: true\n");
    // When
    CliRun run = init("--pair", "CRM:CRM", "--pair", "GL:GL");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(read(env)).contains("jdbc:oracle:thin:@//qa:1521/X").contains("GL:");
    assertThat(read(tables)).isEqualTo("edited: true\n");
    assertThat(JobConfig.load(job()).transfers()).hasSize(2);
    assertThat(run.out()).contains("Updated: " + env).contains("Unchanged: " + tables);
  }

  @Test
  void initKeepsExistingSecretsAndAddsOnlyMissingOnes() throws IOException {
    // Spec: README.md > Initialization
    // Given
    Files.createDirectories(config());
    Path secrets = config().resolve("qa.secrets.json");
    Files.writeString(secrets, "{\"CRM\": \"enc:v1:aes256gcm:AAAA:BBBB\"}");
    // When
    init("--pair", "CRM:CRM_COPY");
    // Then
    assertThat(read(secrets))
        .contains("enc:v1:aes256gcm:AAAA:BBBB")
        .contains("\"CRM_COPY\" : \"\"");
  }

  @Test
  void initCreatesTheMasterKey() {
    // Spec: README.md > Local secrets (cdb-init creates the key)
    // When
    init("--pair", "CRM:CRM");
    // Then
    assertThat(MasterKey.keyPath(home)).exists();
  }

  @Test
  void initAddsDatabasesToAnEnvironmentFileThatOnlyDeclaresProtection() throws IOException {
    // Spec: README.md > Protected environments (file with only protected: true)
    // Given
    Files.createDirectories(config());
    Path env = config().resolve("qa.yml");
    Files.writeString(env, "version: 1\nenvironment: qa\nprotected: true\n");
    // When
    CliRun run = init("--pair", "CRM:CRM");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(read(env)).contains("protected: true").contains("CRM:");
  }

  @Test
  void initFailsWhenTheEnvironmentFileDeclaresAnotherEnvironment() throws IOException {
    // Spec: README.md > Initialization
    // Given
    Files.createDirectories(config());
    Files.writeString(config().resolve("qa.yml"), "version: 1\nenvironment: prod\n");
    // When
    CliRun run = init("--pair", "CRM:CRM");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("declares environment 'prod'");
    assertThat(job()).doesNotExist();
  }

  @Test
  void initRejectsAJobFileAndAnEnvironmentFileAtTheSamePathAndWritesNothing() {
    // Spec: README.md > Initialization (never overwrites)
    // Given: the configuration directory is the job directory and the environment is "job"
    for (String environment : List.of("job", "JOB")) {
      // When
      CliRun run =
          CliRun.init(
              NO_ENV,
              home,
              "--job",
              job().toString(),
              "--config-dir",
              job().toString(),
              "--environment",
              environment,
              "--pair",
              "CRM:CRM");
      // Then
      assertThat(run.exitCode()).isEqualTo(1);
      assertThat(run.err()).contains("same path");
      assertThat(job()).doesNotExist();
      assertThat(MasterKey.keyPath(home)).doesNotExist();
    }
  }

  @Test
  void initFailsWithoutPairs() {
    // Spec: README.md > Initialization (at least one --pair)
    // When
    CliRun run = init();
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("At least one pair").contains("Usage:");
  }

  @Test
  void initRejectsMalformedPairs() {
    // Spec: README.md > Initialization
    // When
    CliRun threeParts = init("--pair", "oracle:CRM:CRM");
    CliRun dotted = init("--pair", "CRM.X:CRM");
    CliRun badEngine = init("--pair", "mysql:CRM:oracle:CRM");
    // Then
    assertThat(threeParts.err()).contains("Invalid pair 'oracle:CRM:CRM'");
    assertThat(dotted.err()).contains("Invalid source alias 'CRM.X'");
    assertThat(badEngine.err()).contains("Unsupported engine 'mysql'");
    assertThat(job()).doesNotExist();
  }

  @Test
  void initRejectsRepeatedPairs() {
    // Spec: README.md > Initialization
    // When
    CliRun run = init("--pair", "CRM:CRM", "--pair", "crm:crm");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("CRM:CRM is given more than once");
  }

  @Test
  void initFailsOnAnEnvironmentFileWithASecondDocumentAndLeavesItUntouched() throws IOException {
    // Spec: README.md > Initialization (existing entries are never lost)
    // Given
    Files.createDirectories(config());
    Path env = config().resolve("qa.yml");
    String content = "version: 1\nenvironment: qa\n---\ndatabases:\n  GL: {}\n";
    Files.writeString(env, content);
    // When
    CliRun run = init("--pair", "CRM:CRM");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(read(env)).isEqualTo(content);
    assertThat(job()).doesNotExist();
  }

  @Test
  void initFailsOnMalformedJobFileWithoutEchoingItAndWritesNothing() throws IOException {
    // Spec: README.md > Initialization
    // Given
    Files.createDirectories(job());
    Files.writeString(job().resolve(JobConfig.FILE), "version: 1\ntransfers: [secret-token\n");
    // When
    CliRun run = init("--pair", "CRM:CRM");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).doesNotContain("secret-token");
    assertThat(job().resolve("CRM.CRM.tables.yml")).doesNotExist();
    assertThat(config()).doesNotExist();
  }

  @Test
  void initRefusesAJobFileWithTheOldStepsKeyAndWritesNothing() throws IOException {
    // Spec: README.md > Initialization; DEC-029
    // Given
    Files.createDirectories(job());
    Files.writeString(job().resolve(JobConfig.FILE), "version: 1\nsteps: []\n");
    // When
    CliRun run = init("--pair", "CRM:CRM");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).contains("'transfers'");
    assertThat(job().resolve("CRM.CRM.tables.yml")).doesNotExist();
    assertThat(config()).doesNotExist();
  }
}
