package cl.etimo.conciliumdb;

import cl.etimo.conciliumdb.core.ColumnType;
import cl.etimo.conciliumdb.db.TableDescription;
import cl.etimo.conciliumdb.db.oracle.OracleEngine;
import cl.etimo.conciliumdb.db.postgresql.PostgresqlEngine;

/**
 * Test helper: columns as each engine describes them from its data dictionary, through the engines'
 * public column factories, on a Unicode database unless a character set is given.
 */
public final class Columns {

  private Columns() {}

  /** An Oracle column from its {@code ALL_TAB_COLS} type, on an AL32UTF8 database. */
  public static TableDescription.Column oracle(
      String dataType, int length, Integer precision, Integer scale) {
    return oracleIn("AL32UTF8", dataType, length, precision, scale);
  }

  /** An Oracle column on a database whose character set is {@code charset}. */
  public static TableDescription.Column oracleIn(
      String charset, String dataType, int length, Integer precision, Integer scale) {
    return OracleEngine.column(
        "C", dataType, length, precision, scale, true, false, charset, "AL16UTF16");
  }

  public static ColumnType ora(String dataType) {
    return oracle(dataType, 100, null, null).type();
  }

  public static ColumnType ora(String dataType, Integer precision, Integer scale) {
    return oracle(dataType, 22, precision, scale).type();
  }

  /** A PostgreSQL column from its catalog type, on a UTF8 database. */
  public static TableDescription.Column postgresql(String fullType, String baseType, int modifier) {
    return postgresqlIn("UTF8", fullType, baseType, modifier);
  }

  public static TableDescription.Column postgresqlIn(
      String encoding, String fullType, String baseType, int modifier) {
    return PostgresqlEngine.column("c", fullType, baseType, modifier, true, false, encoding);
  }

  public static ColumnType pg(String baseType) {
    return postgresql(baseType, baseType, -1).type();
  }

  /** {@code numeric(precision, scale)}. */
  public static ColumnType pgNumeric(int precision, int scale) {
    return postgresql(
            "numeric(" + precision + "," + scale + ")",
            "numeric",
            ((precision << 16) | (scale & 0x7ff)) + 4)
        .type();
  }

  /** {@code timestamp(fraction)} or {@code timestamptz(fraction)}. */
  public static ColumnType pgTimestamp(String baseType, int fraction) {
    return postgresql(baseType + "(" + fraction + ")", baseType, fraction).type();
  }
}
