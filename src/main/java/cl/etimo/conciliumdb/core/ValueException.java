package cl.etimo.conciliumdb.core;

/**
 * A value the target would alter, or that a conversion cannot carry exactly (DEC-007, DEC-020). The
 * message states the reason only, never the value: the caller adds the table, the column and the
 * row position with {@link #at}.
 */
public final class ValueException extends ConciliumDbException {

  private static final long serialVersionUID = 1L;

  private final String reason;

  public ValueException(String reason) {
    super(reason);
    this.reason = reason;
  }

  /** The reason, without table, column or row. */
  public String reason() {
    return reason;
  }

  /**
   * The failure of the table: {@code Table 'T', column 'C', row 12 of the source: <reason>.}
   *
   * @param row 1-based position of the row in its stream
   * @param side {@code source} or {@code target}
   */
  public ConciliumDbException at(String table, String column, long row, String side) {
    return new ConciliumDbException(
        "Table '"
            + table
            + "', column '"
            + column
            + "', row "
            + row
            + " of the "
            + side
            + ": "
            + reason
            + ".");
  }
}
