package cl.etimo.conciliumdb.integration;

import cl.etimo.conciliumdb.core.KeyOrder;
import cl.etimo.conciliumdb.core.Values;
import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.TableDescription;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

/**
 * Test helper for the key order integration tests (README.md > "Key order"): one table per key
 * family, filled with values whose order differs between collations, code units and signed bytes,
 * read back through {@link ReadQuery} in the engine's key order.
 */
public final class KeyOrderFixture {

  /** Text whose code point order differs from UTF-16 order, case-folded and accent orders. */
  public static final List<Object> TEXT =
      Arrays.asList(null, "b", "A", "a", "ab", "é", "～", "😀", "a\t", "Z", "0", "~", "e");

  public static final List<Object> NUMBERS =
      Arrays.asList(
          null,
          new BigDecimal("100"),
          new BigDecimal("-10"),
          new BigDecimal("-9.5"),
          BigDecimal.ZERO,
          new BigDecimal("1.5"),
          BigDecimal.ONE,
          new BigDecimal("12345678901234567890"));

  /** Bytes whose unsigned order differs from their signed order. */
  public static final List<Object> BYTES =
      Arrays.asList(
          null,
          new byte[] {(byte) 0xff},
          new byte[] {0x00, 0x00},
          new byte[] {0x7f},
          new byte[] {(byte) 0x80},
          new byte[] {0x00},
          new byte[] {0x01});

  public static final List<Object> INSTANTS =
      Arrays.asList(
          null,
          Instant.parse("2026-06-01T12:00:00Z"),
          Instant.parse("1999-12-31T23:59:59.999999Z"),
          Instant.parse("2026-06-01T11:59:59.000001Z"),
          Instant.parse("1970-01-01T00:00:00Z"));

  private KeyOrderFixture() {}

  /** The table name and the values of each key family. */
  public static Map<String, List<Object>> tables() {
    return Map.of(
        "KO_TEXT", TEXT, "KO_NUMBER", NUMBERS, "KO_BINARY", BYTES, "KO_INSTANT", INSTANTS);
  }

  /**
   * Creates {@code table} with an {@code ID} integer and a key column {@code K} of type {@code
   * keyType}, and inserts {@code values} through the engine's placeholders and binding.
   */
  public static TableDescription.Column create(
      DatabaseEngine engine,
      Connection connection,
      String table,
      String idType,
      String keyType,
      List<Object> values)
      throws SQLException {
    try (Statement statement = connection.createStatement()) {
      statement.execute(
          "CREATE TABLE "
              + ReadQuery.quote(table)
              + " (\"ID\" "
              + idType
              + " NOT NULL, \"K\" "
              + keyType
              + ")");
    }
    TableDescription description = engine.describe(connection, null, table).orElseThrow();
    TableDescription.Column key = description.column("K").orElseThrow();
    if (key.keyUnsupported() != null) {
      throw new IllegalStateException(key.keyUnsupported());
    }
    try (PreparedStatement insert =
        connection.prepareStatement(
            "INSERT INTO "
                + ReadQuery.quote(table)
                + " (\"ID\", \"K\") VALUES (?, "
                + engine.placeholder(key.type())
                + ")")) {
      for (int i = 0; i < values.size(); i++) {
        insert.setInt(1, i);
        engine.bind(insert, 2, values.get(i), key.type());
        insert.executeUpdate();
      }
    }
    return key;
  }

  /** The key values of {@code table} in the order the engine's ordered read returns them. */
  public static List<Object> readOrdered(
      DatabaseEngine engine, Connection connection, String table, TableDescription.Column key)
      throws SQLException {
    String sql = ReadQuery.sql(engine, null, table, List.of(key), List.of(key), null, null, false);
    List<Object> keys = new ArrayList<>();
    try (Statement statement = connection.createStatement();
        ResultSet rows = statement.executeQuery(sql)) {
      while (rows.next()) {
        keys.add(engine.read(rows, 1, key.type()));
      }
    }
    return keys;
  }

  /**
   * Checks {@code keys} with the {@link KeyOrder.Checker} of {@code comparatorEngine}'s comparator
   * (the merge's check), not unique: it fails if the database's order is not the canonical one.
   */
  public static void check(
      DatabaseEngine comparatorEngine,
      TableDescription.Column key,
      String table,
      List<Object> keys) {
    KeyOrder order = new KeyOrder(List.of(comparatorEngine.keyComparator(key.type())));
    KeyOrder.Checker checker = order.checker(table, "source", false);
    for (Object value : keys) {
      checker.next(Arrays.asList(value));
    }
  }

  /** Whether two key sequences hold equal values ({@link Values#equal}) in the same order. */
  public static boolean same(List<Object> a, List<Object> b) {
    if (a.size() != b.size()) {
      return false;
    }
    for (int i = 0; i < a.size(); i++) {
      if (!Values.equal(a.get(i), b.get(i))) {
        return false;
      }
    }
    return true;
  }

  /** {@code values} sorted by the canonical key order: {@code NULL} first, then the comparator. */
  public static List<Object> sorted(
      DatabaseEngine engine, TableDescription.Column key, List<Object> values) {
    KeyOrder order = new KeyOrder(List.of(engine.keyComparator(key.type())));
    List<Object> sorted = new ArrayList<>(values);
    sorted.sort((a, b) -> order.compare(Arrays.asList(a), Arrays.asList(b)));
    return sorted;
  }
}
