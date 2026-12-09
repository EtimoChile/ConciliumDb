package cl.etimo.conciliumdb.core;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Reader;
import java.io.StringReader;
import java.nio.CharBuffer;
import java.nio.charset.CharsetEncoder;
import java.util.Arrays;

/** Streaming operations on {@link Lob} values, in bounded memory. */
final class Lobs {

  private static final int CHUNK = 8192;

  private Lobs() {}

  /** The whole value as a {@code String} or a {@code byte[]}, for a column that is not a LOB. */
  static Object materialize(Lob lob) {
    try {
      if (lob.binary()) {
        try (InputStream in = lob.bytes()) {
          return in.readAllBytes();
        }
      }
      try (Reader in = lob.characters()) {
        StringBuilder text = new StringBuilder();
        char[] chunk = new char[CHUNK];
        for (int n = in.read(chunk); n >= 0; n = in.read(chunk)) {
          text.append(chunk, 0, n);
        }
        return text.toString();
      }
    } catch (IOException e) {
      throw failed();
    }
  }

  /** Whether two values are equal, at least one of them a LOB, comparing chunk by chunk. */
  static boolean equal(Object a, Object b) {
    if (a == null || b == null) {
      return false;
    }
    boolean binary = a instanceof Lob lob ? lob.binary() : a instanceof byte[];
    try {
      if (binary) {
        try (InputStream x = bytes(a);
            InputStream y = bytes(b)) {
          byte[] left = new byte[CHUNK];
          byte[] right = new byte[CHUNK];
          while (true) {
            int n = x.readNBytes(left, 0, CHUNK);
            int m = y.readNBytes(right, 0, CHUNK);
            if (n != m || !Arrays.equals(left, 0, n, right, 0, m)) {
              return false;
            }
            if (n < CHUNK) {
              return true;
            }
          }
        }
      }
      try (Reader x = characters(a);
          Reader y = characters(b)) {
        char[] left = new char[CHUNK];
        char[] right = new char[CHUNK];
        while (true) {
          int n = fill(x, left);
          int m = fill(y, right);
          if (n != m || !Arrays.equals(left, 0, n, right, 0, m)) {
            return false;
          }
          if (n < CHUNK) {
            return true;
          }
        }
      }
    } catch (IOException e) {
      throw failed();
    }
  }

  /** Fails when the column's character set cannot store every character of the value. */
  static void requireRepertoire(Lob lob, ColumnType type) {
    if (lob.binary() || type.repertoire() == null) {
      return;
    }
    // the sets checked are single-byte ones, so a chunk can be checked character by character
    CharsetEncoder encoder = type.repertoire().newEncoder();
    try (Reader in = lob.characters()) {
      char[] chunk = new char[CHUNK];
      for (int n = in.read(chunk); n >= 0; n = in.read(chunk)) {
        encoder.reset();
        for (int i = 0; i < n; i++) {
          if (Character.isSurrogate(chunk[i])) {
            throw unsupportedCharacter(type);
          }
        }
        if (!encoder.canEncode(CharBuffer.wrap(chunk, 0, n))) {
          throw unsupportedCharacter(type);
        }
      }
    } catch (IOException e) {
      throw failed();
    }
  }

  private static ValueException unsupportedCharacter(ColumnType type) {
    return new ValueException(
        "the text holds a character that the target's character set "
            + type.characterSet()
            + " cannot store (it would be replaced)");
  }

  private static InputStream bytes(Object value) {
    return value instanceof Lob lob ? lob.bytes() : new ByteArrayInputStream((byte[]) value);
  }

  private static Reader characters(Object value) {
    return value instanceof Lob lob ? lob.characters() : new StringReader((String) value);
  }

  private static int fill(Reader in, char[] chunk) throws IOException {
    int filled = 0;
    while (filled < chunk.length) {
      int n = in.read(chunk, filled, chunk.length - filled);
      if (n < 0) {
        break;
      }
      filled += n;
    }
    return filled;
  }

  private static ConciliumDbException failed() {
    return new ConciliumDbException("Unable to read a LOB.");
  }
}
