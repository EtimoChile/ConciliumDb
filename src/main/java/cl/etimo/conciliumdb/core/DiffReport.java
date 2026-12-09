package cl.etimo.conciliumdb.core;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileAttribute;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.HexFormat;
import java.util.List;

/**
 * The CSV file of {@code cdb-diff --report} (README.md > "Difference report", DEC-024). It holds
 * the key values of the differing rows and no other value. It never replaces a file, and closing it
 * before {@link #complete} removes it, so that a failed run leaves no partial report.
 */
public final class DiffReport implements AutoCloseable {

  private final Path path;
  private final BufferedWriter writer;
  private long lines;
  private boolean complete;

  private DiffReport(Path path, BufferedWriter writer) {
    this.path = path;
    this.writer = writer;
  }

  /** Creates the file, readable by its owner only where the file system allows it. */
  public static DiffReport create(Path path) {
    try {
      FileAttribute<?>[] attributes =
          path.getFileSystem().supportedFileAttributeViews().contains("posix")
              ? new FileAttribute<?>[] {
                PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
              }
              : new FileAttribute<?>[0];
      Files.createFile(path, attributes);
    } catch (FileAlreadyExistsException e) {
      throw new ConciliumDbException(
          "The report file " + path + " already exists; it is never overwritten.");
    } catch (IOException e) {
      throw new ConciliumDbException("Unable to create the report file " + path + ".");
    }
    DiffReport report;
    try {
      report = new DiffReport(path, Files.newBufferedWriter(path, StandardCharsets.UTF_8));
    } catch (IOException e) {
      throw new ConciliumDbException("Unable to write the report file " + path + ".");
    }
    report.write("source,target,table,difference,key,columns");
    return report;
  }

  /**
   * Adds one difference.
   *
   * @param key the key values as the target stores them, in the order of the plan's key
   * @param columns the source names of the columns that differ in an update
   */
  void add(
      JobConfig.Transfer transfer,
      TablePlan plan,
      String difference,
      List<Object> key,
      List<String> columns) {
    StringBuilder object = new StringBuilder("{");
    for (int i = 0; i < key.size(); i++) {
      if (i > 0) {
        object.append(',');
      }
      json(object, plan.columns().get(plan.key().get(i)).source().name());
      object.append(':');
      if (key.get(i) == null) {
        object.append("null");
      } else {
        json(object, text(key.get(i)));
      }
    }
    StringBuilder array = new StringBuilder("[");
    for (int i = 0; i < columns.size(); i++) {
      if (i > 0) {
        array.append(',');
      }
      json(array, columns.get(i));
    }
    write(
        String.join(
            ",",
            field(transfer.source()),
            field(transfer.target()),
            field(plan.name()),
            difference,
            field(object.append('}').toString()),
            field(array.append(']').toString())));
    lines++;
  }

  /** Marks the report as complete, flushes it and returns the number of differences in it. */
  public long complete() {
    try {
      writer.close();
    } catch (IOException e) {
      throw unwritable();
    }
    complete = true;
    return lines;
  }

  @Override
  public void close() {
    if (complete) {
      return;
    }
    try (writer) {
      // closed before the file is removed, which Windows requires
    } catch (IOException e) {
      // the file is removed anyway
    }
    try {
      Files.deleteIfExists(path);
    } catch (IOException e) {
      throw new ConciliumDbException(
          "Unable to remove the incomplete report file " + path + "; delete it.");
    }
  }

  private void write(String line) {
    try {
      writer.write(line);
      writer.write("\r\n");
    } catch (IOException e) {
      throw unwritable();
    }
  }

  private ConciliumDbException unwritable() {
    // the cause is left out: an encoding failure could quote a value
    return new ConciliumDbException("Unable to write the report file " + path + ".");
  }

  private static String text(Object value) {
    return switch (value) {
      case BigDecimal number -> number.toPlainString();
      case byte[] bytes -> HexFormat.of().formatHex(bytes);
      default -> value.toString();
    };
  }

  private static void json(StringBuilder out, String text) {
    out.append('"');
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      switch (c) {
        case '"' -> out.append("\\\"");
        case '\\' -> out.append("\\\\");
        case '\n' -> out.append("\\n");
        case '\r' -> out.append("\\r");
        case '\t' -> out.append("\\t");
        default -> {
          if (c < 0x20) {
            out.append(String.format("\\u%04x", (int) c));
          } else {
            out.append(c);
          }
        }
      }
    }
    out.append('"');
  }

  private static String field(String value) {
    if (value.indexOf(',') < 0
        && value.indexOf('"') < 0
        && value.indexOf('\n') < 0
        && value.indexOf('\r') < 0) {
      return value;
    }
    return '"' + value.replace("\"", "\"\"") + '"';
  }
}
