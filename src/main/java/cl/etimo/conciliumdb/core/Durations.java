package cl.etimo.conciliumdb.core;

import java.util.Locale;

/** Elapsed times as written in the output. */
final class Durations {

  private Durations() {}

  static String of(long nanos) {
    return String.format(Locale.ROOT, "%.2f s", nanos / 1_000_000_000.0);
  }

  static String since(long start) {
    return of(System.nanoTime() - start);
  }
}
