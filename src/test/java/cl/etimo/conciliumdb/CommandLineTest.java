package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;

import cl.etimo.conciliumdb.cli.CdbCrypt;
import cl.etimo.conciliumdb.cli.CdbDiff;
import cl.etimo.conciliumdb.cli.CdbInit;
import cl.etimo.conciliumdb.cli.CdbSync;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Contract: README.md > "Commands" (--help, --version, exit codes). */
class CommandLineTest {

  @TempDir Path home;

  static Stream<Arguments> commands() {
    return Stream.of(
        Arguments.of("cdb-init", (CliRun.Entry) CdbInit::run),
        Arguments.of("cdb-crypt", (CliRun.Entry) CdbCrypt::run),
        Arguments.of("cdb-diff", (CliRun.Entry) CdbDiff::run),
        Arguments.of("cdb-sync", (CliRun.Entry) CdbSync::run));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commands")
  void helpPrintsUsageToStdoutAndTouchesNothing(String name, CliRun.Entry entry) {
    // Spec: README.md > Commands (--help, -h)
    // When
    CliRun longForm = CliRun.run(entry, Map.of(), home, "--help");
    CliRun shortForm = CliRun.run(entry, Map.of(), home, "--environment", "qa", "-h");
    // Then
    assertThat(longForm.exitCode()).isZero();
    assertThat(longForm.out()).contains("Usage: " + name);
    assertThat(longForm.err()).isEmpty();
    assertThat(shortForm.exitCode()).isZero();
    assertThat(home).isEmptyDirectory();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commands")
  void versionPrintsTheCommandNameAndTouchesNothing(String name, CliRun.Entry entry) {
    // Spec: README.md > Commands (--version)
    // When
    CliRun run = CliRun.run(entry, Map.of(), home, "--version");
    // Then
    assertThat(run.exitCode()).isZero();
    assertThat(run.out()).startsWith(name + " ");
    assertThat(home).isEmptyDirectory();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commands")
  void unknownArgumentsFailWithExitCodeOneAndUsage(String name, CliRun.Entry entry) {
    // Spec: README.md > Commands (exit codes)
    // When
    CliRun run = CliRun.run(entry, Map.of(), home, "--environment", "qa", "--bogus");
    // Then
    assertThat(run.exitCode()).isEqualTo(1);
    assertThat(run.err()).startsWith(name + ": Unknown argument: --bogus").contains("Usage:");
    assertThat(home).isEmptyDirectory();
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("commands")
  void optionsGivenTwiceOrWithoutValueFail(String name, CliRun.Entry entry) {
    // Spec: README.md > Commands
    // When
    CliRun twice = CliRun.run(entry, Map.of(), home, "--environment", "qa", "--environment", "x");
    CliRun noValue = CliRun.run(entry, Map.of(), home, "--environment");
    // Then
    assertThat(twice.err()).contains("--environment given more than once");
    assertThat(noValue.err()).contains("--environment requires a value");
  }
}
