package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Contract: README.md > "Installation". Runs the launchers of the generated distribution folder
 * (run by Failsafe after {@code package}; the folder is passed as {@code cdb.dist}).
 */
class DistributionIT {

  private static final List<String> COMMANDS =
      List.of("cdb-diff", "cdb-sync", "cdb-init", "cdb-crypt");

  private static final boolean WINDOWS =
      System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("win");

  @TempDir Path tmp;

  private static Path dist() {
    String dist = System.getProperty("cdb.dist");
    assertThat(dist).as("system property cdb.dist").isNotNull();
    return Path.of(dist);
  }

  private record Result(int exitCode, String output) {}

  private Result launch(String command, String... args) throws Exception {
    return launch(dist(), Map.of(), command, args);
  }

  private Result launch(Path home, Map<String, String> env, String command, String... args)
      throws Exception {
    Path bin = home.resolve("bin");
    List<String> line = new ArrayList<>();
    if (WINDOWS) {
      line.addAll(List.of("cmd", "/c", bin.resolve(command + ".cmd").toString()));
    } else {
      line.addAll(List.of("sh", bin.resolve(command).toString()));
    }
    line.addAll(List.of(args));
    ProcessBuilder builder = new ProcessBuilder(line).redirectErrorStream(true);
    builder.environment().keySet().removeIf(name -> name.startsWith("CDB_"));
    builder.environment().put("JAVA_HOME", System.getProperty("java.home"));
    builder.environment().put("CDB_MASTER_KEY", "ab".repeat(32));
    builder.environment().put("USERPROFILE", tmp.toString());
    builder.environment().put("HOME", tmp.toString());
    builder.environment().putAll(env);
    Process process = builder.start();
    String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    assertThat(process.waitFor(60, TimeUnit.SECONDS)).as("launcher finished").isTrue();
    return new Result(process.exitValue(), output);
  }

  @Test
  void theDistributionHasALauncherPerCommandAndNoBundledDrivers() throws IOException {
    // Spec: README.md > Installation
    // Given
    Path bin = dist().resolve("bin");
    // When
    List<String> jars;
    try (Stream<Path> lib = Files.list(dist().resolve("lib"))) {
      jars = lib.map(p -> p.getFileName().toString()).toList();
    }
    // Then
    for (String command : COMMANDS) {
      assertThat(bin.resolve(command)).isRegularFile();
      assertThat(bin.resolve(command + ".cmd")).isRegularFile();
    }
    assertThat(jars)
        .anyMatch(n -> n.startsWith("conciliumdb-"))
        .anyMatch(n -> n.startsWith("jackson-dataformat-yaml-"))
        .noneMatch(n -> n.startsWith("postgresql-"))
        .noneMatch(n -> n.startsWith("ojdbc"))
        .noneMatch(n -> n.startsWith("h2-"));
    assertThat(dist().resolve("drivers")).isDirectory();
  }

  @Test
  void theArchivesUnpackToAFolderWithoutTheVersion() throws IOException {
    // Spec: README.md > Installation
    // Given
    String base = dist().getParent().toString();
    // When
    List<String> entries;
    try (ZipFile zip = new ZipFile(base + ".zip")) {
      entries = zip.stream().map(ZipEntry::getName).toList();
    }
    // Then
    assertThat(entries)
        .contains("conciliumdb/bin/cdb-sync", "conciliumdb/bin/cdb-sync.cmd")
        .allMatch(n -> n.startsWith("conciliumdb/"));
    assertThat(Path.of(base + ".tar.gz")).isRegularFile();
  }

  @Test
  void theDistributionCarriesTheLicenseAndNoticeFiles() {
    // Spec: README.md > Installation; License and governance
    for (String file :
        List.of(
            "LICENSE",
            "NOTICE",
            "THIRD_PARTY_LICENSES.md",
            "LICENSE-DUAL.md",
            "COMMERCIAL-EDITION-NOTICE.md")) {
      assertThat(dist().resolve(file)).isRegularFile();
    }
  }

  @Test
  void everyLauncherPrintsThePackagedVersion() throws Exception {
    // Spec: README.md > Installation; Commands (--version)
    for (String command : COMMANDS) {
      // When
      Result result = launch(command, "--version");
      // Then
      assertThat(result.exitCode()).as(result.output()).isZero();
      assertThat(result.output().trim()).matches(command + " \\d+\\.\\d+\\.\\d+(-SNAPSHOT)?");
    }
  }

  @Test
  void cdbInitCreatesTheProjectFilesThroughTheLauncher() throws Exception {
    // Spec: README.md > Installation; Initialization
    // Given
    Path job = tmp.resolve("job");
    Path config = tmp.resolve("cfg");
    // When
    Result result =
        launch(
            "cdb-init",
            "--job",
            job.toString(),
            "--environment",
            "dev",
            "--pair",
            "CRM:CRM",
            "--config-dir",
            config.toString());
    // Then
    assertThat(result.exitCode()).as(result.output()).isZero();
    assertThat(job.resolve("job.yml")).isRegularFile();
    assertThat(job.resolve("CRM.CRM.tables.yml")).isRegularFile();
    assertThat(config.resolve("dev.yml")).isRegularFile();
  }

  @Test
  void everyLauncherFailsWithItsUsageWhenGivenNoArguments() throws Exception {
    // Spec: README.md > Installation; Errors (exit code 1 on failure)
    for (String command : COMMANDS) {
      // When
      Result result = launch(command);
      // Then
      assertThat(result.exitCode()).as(command).isEqualTo(1);
      assertThat(result.output()).as(command).contains("Usage: " + command);
    }
  }

  @Test
  void aMovedInstallationRunsWithItsDriversAndTheExtraJvmOptions() throws Exception {
    // Spec: README.md > Installation (drivers/, CDB_JAVA_OPTS)
    // Given: a copy under a path with a space, holding a user's driver jar
    Path home = tmp.resolve("my tools").resolve("conciliumdb");
    try (Stream<Path> files = Files.walk(dist())) {
      for (Path file : files.toList()) {
        Path copy = home.resolve(dist().relativize(file).toString());
        if (Files.isDirectory(file)) {
          Files.createDirectories(copy);
        } else {
          Files.copy(file, copy);
        }
      }
    }
    try (OutputStream out = Files.newOutputStream(home.resolve("drivers/user-driver.jar"));
        JarOutputStream jar = new JarOutputStream(out)) {
      jar.finish();
    }
    // When
    Result result =
        launch(home, Map.of("CDB_JAVA_OPTS", "-XshowSettings:properties"), "cdb-sync", "--version");
    // Then
    assertThat(result.exitCode()).as(result.output()).isZero();
    assertThat(result.output()).contains("java.class.path", "user-driver.jar", "cdb-sync ");
  }
}
