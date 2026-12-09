package cl.etimo.conciliumdb.core;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.BiPredicate;

/**
 * The ordered merge of two streams of one table (README.md > "How the merge works", DEC-005): one
 * pass, constant memory (a group of rows of one non-unique key aside), each stream checked to be in
 * key order while it is read.
 */
public final class Merge {

  /**
   * A row as read.
   *
   * @param number 1-based position in its stream
   * @param key the key values as the target stores them, in key order
   * @param values the values as read, one per synchronized column
   * @param locator the row locator of a target row, {@code null} for a source row
   */
  public record Row(long number, List<Object> key, List<Object> values, String locator) {}

  /** What the merge asks for; a row's LOBs are usable only during the call. */
  public interface Changes {
    void insert(Row source);

    void update(Row source, Row target);

    void delete(Row target);
  }

  /** Rows read on each side and differences found. */
  public record Counts(
      long source, long target, long inserts, long updates, long deletes, long unchanged) {
    /** How many rows differ. */
    public long differences() {
      return inserts + updates + deletes;
    }
  }

  private final KeyOrder order;
  private final boolean delete;
  private final BiPredicate<Row, Row> same;
  private final Changes changes;
  private long inserts;
  private long updates;
  private long deletes;
  private long unchanged;

  private Merge(KeyOrder order, boolean delete, BiPredicate<Row, Row> same, Changes changes) {
    this.order = order;
    this.delete = delete;
    this.same = same;
    this.changes = changes;
  }

  /**
   * Merges the two streams.
   *
   * @param unique whether a key identifies one row on each side
   * @param delete whether target rows that the source does not have are deleted
   * @param same whether a target row already holds the values of a source row
   */
  public static Counts run(
      String table,
      KeyOrder order,
      boolean unique,
      boolean delete,
      Iterator<Row> source,
      Iterator<Row> target,
      BiPredicate<Row, Row> same,
      Changes changes) {
    Merge merge = new Merge(order, delete, same, changes);
    Stream s = new Stream(source, order.checker(table, "source", unique));
    Stream t = new Stream(target, order.checker(table, "target", unique));
    s.advance();
    t.advance();
    while (s.row != null || t.row != null) {
      int result = s.row == null ? 1 : t.row == null ? -1 : order.compare(s.row.key(), t.row.key());
      if (result < 0) {
        merge.insert(s.row);
        s.advance();
      } else if (result > 0) {
        merge.delete(t.row);
        t.advance();
      } else if (unique) {
        merge.pair(s.row, t.row);
        s.advance();
        t.advance();
      } else {
        merge.group(merge.take(s), merge.take(t));
      }
    }
    return new Counts(s.read, t.read, merge.inserts, merge.updates, merge.deletes, merge.unchanged);
  }

  private void insert(Row source) {
    inserts++;
    changes.insert(source);
    release(source);
  }

  private void delete(Row target) {
    if (delete) {
      deletes++;
      changes.delete(target);
    }
    release(target);
  }

  private void pair(Row source, Row target) {
    if (same.test(source, target)) {
      unchanged++;
    } else {
      updates++;
      changes.update(source, target);
    }
    release(source);
    release(target);
  }

  /** The rows of the current row's key, leaving the stream on the next key. */
  private List<Row> take(Stream stream) {
    List<Row> rows = new ArrayList<>();
    List<Object> key = stream.row.key();
    do {
      rows.add(stream.row);
      stream.advance();
    } while (stream.row != null && order.compare(stream.row.key(), key) == 0);
    return rows;
  }

  /** Identical rows are matched first; then pairs are updates and the rest inserts or deletes. */
  private void group(List<Row> source, List<Row> target) {
    List<Row> left = new ArrayList<>();
    for (Row row : source) {
      int match = -1;
      for (int i = 0; i < target.size() && match < 0; i++) {
        if (same.test(row, target.get(i))) {
          match = i;
        }
      }
      if (match < 0) {
        left.add(row);
      } else {
        unchanged++;
        release(row);
        release(target.remove(match));
      }
    }
    int pairs = Math.min(left.size(), target.size());
    for (int i = 0; i < pairs; i++) {
      updates++;
      changes.update(left.get(i), target.get(i));
      release(left.get(i));
      release(target.get(i));
    }
    left.subList(pairs, left.size()).forEach(this::insert);
    target.subList(pairs, target.size()).forEach(this::delete);
  }

  private static void release(Row row) {
    for (Object value : row.values()) {
      if (value instanceof Lob lob) {
        lob.free();
      }
    }
  }

  private static final class Stream {
    private final Iterator<Row> rows;
    private final KeyOrder.Checker checker;
    private Row row;
    private long read;

    Stream(Iterator<Row> rows, KeyOrder.Checker checker) {
      this.rows = rows;
      this.checker = checker;
    }

    void advance() {
      if (!rows.hasNext()) {
        row = null;
        return;
      }
      row = rows.next();
      read++;
      checker.next(row.key());
    }
  }
}
