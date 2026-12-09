package cl.etimo.conciliumdb.db;

import cl.etimo.conciliumdb.core.ConciliumDbException;
import cl.etimo.conciliumdb.core.Lob;
import java.io.InputStream;
import java.io.Reader;
import java.sql.Blob;
import java.sql.Clob;
import java.sql.SQLException;

/** A {@link Lob} over a JDBC LOB locator. */
final class JdbcLob implements Lob {

  private final Blob blob;
  private final Clob clob;

  private JdbcLob(Blob blob, Clob clob) {
    this.blob = blob;
    this.clob = clob;
  }

  static Lob of(Blob blob) {
    return blob == null ? null : new JdbcLob(blob, null);
  }

  static Lob of(Clob clob) {
    return clob == null ? null : new JdbcLob(null, clob);
  }

  @Override
  public boolean binary() {
    return blob != null;
  }

  @Override
  public long length() {
    try {
      return binary() ? blob.length() : clob.length();
    } catch (SQLException e) {
      throw failed(e);
    }
  }

  @Override
  public Reader characters() {
    try {
      return clob.getCharacterStream();
    } catch (SQLException e) {
      throw failed(e);
    }
  }

  @Override
  public InputStream bytes() {
    try {
      return blob.getBinaryStream();
    } catch (SQLException e) {
      throw failed(e);
    }
  }

  @Override
  public void free() {
    try {
      if (binary()) {
        blob.free();
      } else {
        clob.free();
      }
    } catch (SQLException e) {
      throw failed(e);
    }
  }

  private static ConciliumDbException failed(SQLException e) {
    // the driver's message is not propagated: it may quote content
    return new ConciliumDbException(
        "Unable to read a LOB (SQLState "
            + e.getSQLState()
            + ", error code "
            + e.getErrorCode()
            + ").");
  }
}
