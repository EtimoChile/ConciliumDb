package cl.etimo.conciliumdb.core;

import java.io.InputStream;
import java.io.Reader;

/**
 * A large value left in the database until it is needed (README.md > "Comparing values"): it is
 * compared and written by streaming, in bounded memory. Every stream starts at the beginning of the
 * value. Failures are reported as {@link ConciliumDbException}.
 */
public interface Lob {

  /** Whether the content is bytes ({@code BLOB}) rather than characters. */
  boolean binary();

  /** Length in bytes, or in Java characters for a character value. */
  long length();

  /** The content of a character value. */
  Reader characters();

  /** The content of a binary value. */
  InputStream bytes();

  /** Releases what the driver holds for this value; it is not used afterwards. */
  void free();
}
