package cl.etimo.conciliumdb.core;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;

/**
 * The canonical key order (README.md > "Key order", DEC-006): how the merge compares the keys of
 * two rows, column by column, {@code NULL} first. Each engine supplies the {@code ORDER BY}
 * expression that produces this order and the comparator of each of its key columns; every stream
 * is checked against it while it is read ({@link #checker}).
 */
public final class KeyOrder {

  /** Text by Unicode code point, which is the byte order of its UTF-8 encoding. */
  public static final Comparator<Object> CODE_POINTS =
      (a, b) -> compareCodePoints((String) a, (String) b, false);

  /**
   * Text compared blank-padded: the shorter value is extended with spaces (Oracle {@code CHAR}).
   */
  public static final Comparator<Object> BLANK_PADDED =
      (a, b) -> compareCodePoints((String) a, (String) b, true);

  /**
   * Text without its trailing U+0020 blanks (PostgreSQL {@code char(n)} ignores them); a trailing
   * tab or line break stays significant.
   */
  public static final Comparator<Object> TRAILING_BLANKS_IGNORED =
      (a, b) ->
          compareCodePoints(
              Values.withoutTrailingBlanks((String) a),
              Values.withoutTrailingBlanks((String) b),
              false);

  /** Exact numbers by value: {@code 1} and {@code 1.00} are equal. */
  public static final Comparator<Object> NUMBERS =
      (a, b) -> ((BigDecimal) a).compareTo((BigDecimal) b);

  /** Unsigned bytes, a shorter prefix first. */
  public static final Comparator<Object> BYTES =
      (a, b) -> Arrays.compareUnsigned((byte[]) a, (byte[]) b);

  /** Local date-times and instants: their natural order, free of any time zone. */
  @SuppressWarnings({"unchecked", "rawtypes"})
  public static final Comparator<Object> NATURAL = (a, b) -> ((Comparable) a).compareTo(b);

  private final List<Comparator<Object>> columns;

  /** The order of a key whose columns compare, in this order, by {@code columns}. */
  public KeyOrder(List<Comparator<Object>> columns) {
    if (columns.isEmpty()) {
      throw new IllegalArgumentException("a key has at least one column");
    }
    this.columns = List.copyOf(columns);
  }

  /** Compares two keys (canonical values, one per key column), {@code NULL} first. */
  public int compare(List<Object> a, List<Object> b) {
    for (int i = 0; i < columns.size(); i++) {
      Object x = a.get(i);
      Object y = b.get(i);
      int result;
      if (x == null || y == null) {
        result = x == null ? (y == null ? 0 : -1) : 1;
      } else {
        result = columns.get(i).compare(x, y);
      }
      if (result != 0) {
        return result;
      }
    }
    return 0;
  }

  /**
   * A checker for one stream of {@code table}: every key must be greater than the previous one, or
   * not smaller when {@code unique} is false (a declared key that is not the primary key).
   *
   * @param side {@code source} or {@code target}, for the message
   */
  public Checker checker(String table, String side, boolean unique) {
    return new Checker(table, side, unique);
  }

  /** Checks one stream's keys as they are read (README.md > "How the merge works"). */
  public final class Checker {
    private final String table;
    private final String side;
    private final boolean unique;
    private List<Object> previous;
    private long row;

    private Checker(String table, String side, boolean unique) {
      this.table = table;
      this.side = side;
      this.unique = unique;
    }

    /**
     * Accepts the key of the next row, or fails naming the table, the side and the row position,
     * never the key.
     */
    public void next(List<Object> key) {
      row++;
      if (previous != null) {
        int order = compare(previous, key);
        if (order > 0) {
          throw new ConciliumDbException(
              "Table '"
                  + table
                  + "': the "
                  + side
                  + " rows are not in key order at row "
                  + row
                  + ": the database did not sort them as ConciliumDb's key order expects, so the"
                  + " table is not merged.");
        }
        if (order == 0 && unique) {
          throw new ConciliumDbException(
              "Table '"
                  + table
                  + "': rows "
                  + (row - 1)
                  + " and "
                  + row
                  + " of the "
                  + side
                  + " have the same key, which should be unique, so the table is not merged.");
        }
      }
      previous = key;
    }
  }

  private static int compareCodePoints(String a, String b, boolean padded) {
    int i = 0;
    int j = 0;
    while (i < a.length() || j < b.length()) {
      if (!padded && (i >= a.length() || j >= b.length())) {
        return i >= a.length() ? -1 : 1;
      }
      int x = i < a.length() ? a.codePointAt(i) : ' ';
      int y = j < b.length() ? b.codePointAt(j) : ' ';
      if (x != y) {
        return Integer.compare(x, y);
      }
      i += i < a.length() ? Character.charCount(x) : 1;
      j += j < b.length() ? Character.charCount(y) : 1;
    }
    return 0;
  }
}
