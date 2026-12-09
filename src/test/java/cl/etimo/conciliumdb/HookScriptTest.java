package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.SqlScript;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.Engines;
import java.util.List;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Contract: README.md > "SQL hooks" (where a statement ends in each engine's dialect). */
class HookScriptTest {

  private static List<String> split(String engine, String script) {
    DatabaseEngine target = Engines.engine(engine);
    return SqlScript.statements(script, target).stream().map(SqlScript.Statement::sql).toList();
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource(
      delimiter = '~',
      quoteCharacter = '^',
      value = {
        "postgresql~ SELECT E'O\\'Brien; x'",
        "postgresql~ SELECT $$it's$$",
        "postgresql~ SELECT $tag$a 'b$tag$",
        "postgresql~ SELECT /* a /* b; */ c' ; */ 1",
        "oracle~ SELECT q'[It's; here]' FROM dual",
        "oracle~ SELECT nq'{It's; here}' FROM dual"
      })
  void theEnginesOwnQuotedSectionsNeitherSplitNorFail(String engine, String statement) {
    // When
    List<String> statements = split(engine, statement + ";\nSELECT 2;");

    // Then
    assertThat(statements).containsExactly(statement, "SELECT 2");
  }

  @ParameterizedTest(name = "{0}: {1}")
  @CsvSource(
      delimiter = '~',
      quoteCharacter = '^',
      value = {
        "postgresql~ SELECT E'a\\'~ Unterminated string literal",
        "postgresql~ SELECT $$a~ Unterminated string literal",
        "postgresql~ SELECT 1 /* a /* b */~ Unterminated comment",
        "oracle~ SELECT q'[a~ Unterminated string literal",
        "postgresql~ DO $$ BEGIN PERFORM 1; END $$~ no procedural blocks"
      })
  void whatCannotBeRunIsRefusedBeforeAnyStatement(String engine, String script, String reason) {
    assertThatThrownBy(() -> split(engine, script))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining(reason);
  }
}
