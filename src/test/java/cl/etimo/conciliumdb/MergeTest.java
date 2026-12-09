package cl.etimo.conciliumdb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.Merge;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class MergeTest {

  private final List<String> changes = new ArrayList<>();

  /** Rows written as {@code key:value}. */
  private static List<Merge.Row> rows(String... entries) {
    List<Merge.Row> rows = new ArrayList<>();
    for (String entry : entries) {
      String[] parts = entry.split(":");
      rows.add(
          new Merge.Row(rows.size() + 1L, List.of(parts[0]), List.of(parts[0], parts[1]), entry));
    }
    return rows;
  }

  private Merge.Counts merge(
      boolean unique, boolean delete, List<Merge.Row> source, List<Merge.Row> target) {
    return Merge.run(
        "T",
        new KeyOrder(List.of(KeyOrder.CODE_POINTS)),
        unique,
        delete,
        source.iterator(),
        target.iterator(),
        (s, t) -> s.values().equals(t.values()),
        new Merge.Changes() {
          @Override
          public void insert(Merge.Row row) {
            changes.add("insert " + row.values());
          }

          @Override
          public void update(Merge.Row source, Merge.Row target) {
            changes.add("update " + target.locator() + " to " + source.values());
          }

          @Override
          public void delete(Merge.Row row) {
            changes.add("delete " + row.locator());
          }
        });
  }

  @Test
  void rowsAreInsertedUpdatedDeletedOrLeftAlone() {
    // Spec: README.md > How the merge works
    // Given
    List<Merge.Row> source = rows("a:1", "b:2", "d:4", "e:5");
    List<Merge.Row> target = rows("b:2", "c:3", "d:old");

    // When
    Merge.Counts counts = merge(true, true, source, target);

    // Then
    assertThat(changes)
        .containsExactly("insert [a, 1]", "delete c:3", "update d:old to [d, 4]", "insert [e, 5]");
    assertThat(counts).isEqualTo(new Merge.Counts(4, 3, 2, 1, 1, 1));
  }

  @Test
  void targetOnlyRowsStayWhenDeletesAreNotAsked() {
    // Spec: README.md > Tables file (delete defaults to false)
    // Given
    List<Merge.Row> target = rows("a:1", "b:2");

    // When
    Merge.Counts counts = merge(true, false, rows(), target);

    // Then
    assertThat(changes).isEmpty();
    assertThat(counts).isEqualTo(new Merge.Counts(0, 2, 0, 0, 0, 0));
  }

  @Test
  void rowsSharingANonUniqueKeyMatchIdenticalOnesFirst() {
    // Spec: README.md > How the merge works (non-unique keys)
    // Given
    List<Merge.Row> source = rows("k:1", "k:2", "k:3", "k:3");
    List<Merge.Row> target = rows("k:3", "k:9", "k:2");

    // When
    Merge.Counts counts = merge(false, true, source, target);

    // Then
    assertThat(changes).containsExactly("update k:9 to [k, 1]", "insert [k, 3]");
    assertThat(counts).isEqualTo(new Merge.Counts(4, 3, 1, 1, 0, 2));
  }

  @Test
  void aStreamOutOfKeyOrderFailsWithoutNamingKeys() {
    // Spec: README.md > Key order (the order of both streams is verified)
    // Given
    List<Merge.Row> source = rows("zebra:1", "apple:2");

    // When / Then
    assertThatThrownBy(() -> merge(true, true, source, rows()))
        .isInstanceOf(ConciliumDbException.class)
        .hasMessageContaining("T")
        .message()
        .doesNotContain("zebra", "apple");
  }

  @Test
  void aRepeatedKeyFailsWhenTheKeyIsUnique() {
    // Spec: README.md > How the merge works (duplicate keys)
    // Given
    List<Merge.Row> source = rows("a:1", "a:2");

    // When / Then
    assertThatThrownBy(() -> merge(true, true, source, rows()))
        .isInstanceOf(ConciliumDbException.class);
  }
}
