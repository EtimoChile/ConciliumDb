package cl.etimo.conciliumdb.core;

import cl.etimo.conciliumdb.db.DatabaseEngine;
import cl.etimo.conciliumdb.db.ReadQuery;
import cl.etimo.conciliumdb.db.Reference;
import cl.etimo.conciliumdb.db.StoredTable;
import cl.etimo.conciliumdb.db.TableDescription;
import java.io.PrintStream;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Runs the transfers of a job, comparing ({@code cdb-diff}) or applying ({@code cdb-sync}) them
 * (README > "Commands" and "Applying changes", DEC-008).
 */
public final class JobRunner {

  /** One side of a job: its environment and how to connect to its databases. */
  public record Side(EnvironmentConfig environment, ConnectionResolver connections) {}

  /**
   * What a run found or did.
   *
   * @param differences rows that differ (compare), or rows the target reports as changed (apply)
   * @param missed updates and deletes that affected no row, which make an apply fail (DEC-021)
   */
  public record Result(long differences, long missed) {}

  /** A table of the transfer being run, with what is still to be printed about it. */
  private static final class Work {
    private final TablePlan plan;
    private final Limits limits;
    private Merge.Counts counts;
    private TableWriter writer;

    /** Whether another table of the transfer references this one by foreign key. */
    private boolean referenced;

    /** The condition that no other row references a row deleted, for a self-referencing table. */
    private String guard;

    private long nanos;

    Work(TablePlan plan, Limits limits) {
      this.plan = plan;
      this.limits = limits;
    }
  }

  private static final int SNAPSHOT_ATTEMPTS = 15;

  private final JobConfig job;
  private final Side source;
  private final Side target;
  private final Function<String, DatabaseEngine> engines;
  private final PrintStream out;
  private final PrintStream err;
  private final String confirmation;

  /** The difference report of the running compare, or {@code null}. */
  private DiffReport differenceReport;

  /**
   * @param confirmation the environment named by {@code --confirm}, or {@code null}
   */
  public JobRunner(
      JobConfig job,
      Side source,
      Side target,
      Function<String, DatabaseEngine> engines,
      PrintStream out,
      PrintStream err,
      String confirmation) {
    this.job = job;
    this.source = source;
    this.target = target;
    this.engines = engines;
    this.out = out;
    this.err = err;
    this.confirmation = confirmation;
  }

  /** Compares every transfer; writes nothing to the databases and runs no hooks. */
  public Result compare() {
    return run(false);
  }

  /** Like {@link #compare()}, also listing every difference in {@code report}. */
  public Result compare(DiffReport report) {
    differenceReport = report;
    try {
      return run(false);
    } finally {
      differenceReport = null;
    }
  }

  /** Synchronizes every transfer. */
  public Result apply() {
    return run(true);
  }

  private Result run(boolean apply) {
    long differences = 0;
    long missed = 0;
    // every target database is checked before anything is written
    List<Boolean> unmarked = apply ? unmarkedTargets() : List.of();
    for (JobConfig.Transfer transfer : job.transfers()) {
      String label =
          transfer.source()
              + " ("
              + source.environment().environment()
              + ") -> "
              + transfer.target()
              + " ("
              + target.environment().environment()
              + ") "
              + transfer.position()
              + " of "
              + job.transfers().size();
      try {
        Result result =
            transfer(transfer, label, apply, apply && unmarked.get(transfer.position() - 1));
        differences += result.differences();
        missed += result.missed();
      } catch (ConciliumDbException e) {
        throw new ConciliumDbException(
            "Job '" + job.name() + "', transfer " + label + ": " + e.getMessage(), e);
      }
    }
    return new Result(differences, missed);
  }

  /**
   * Whether the target database of each transfer lacks the unprotection marker of the target
   * environment (DEC-031). Such a database is protected: writing to it needs {@code --confirm}
   * naming the environment, like a protected environment, and it gets the default limits.
   */
  private List<Boolean> unmarkedTargets() {
    String environment = target.environment().environment();
    List<Boolean> unmarked = new ArrayList<>();
    for (JobConfig.Transfer transfer : job.transfers()) {
      DatabaseEngine engine =
          engines.apply(target.environment().database(transfer.target()).engine());
      boolean missing;
      try (Connection connection = target.connections().resolve(transfer.target())) {
        missing = !engine.unprotectionMarker(connection).filter(environment::equals).isPresent();
      } catch (SQLException e) {
        throw new ConciliumDbException(
            "database error (SQLState "
                + e.getSQLState()
                + ", error code "
                + e.getErrorCode()
                + ").");
      }
      if (missing && !environment.equals(confirmation)) {
        throw new ConciliumDbException(
            "Database '"
                + transfer.target()
                + "' of environment '"
                + environment
                + "' is protected: it has no "
                + DatabaseEngine.UNPROTECTION_TABLE
                + " table (visible to its user) with one row naming '"
                + environment
                + "'. Add --confirm "
                + environment
                + " to write to it.");
      }
      unmarked.add(missing);
    }
    return unmarked;
  }

  private Result transfer(
      JobConfig.Transfer transfer, String label, boolean apply, boolean unmarked) {
    long start = System.nanoTime();
    TablesConfig tables = TablesConfig.load(transfer.tables());
    EnvironmentConfig.DatabaseSettings from = source.environment().database(transfer.source());
    EnvironmentConfig.DatabaseSettings to = target.environment().database(transfer.target());
    DatabaseEngine sourceEngine = engines.apply(from.engine());
    DatabaseEngine targetEngine = engines.apply(to.engine());
    List<SqlScript.Statement> pre = apply ? Hooks.read(transfer.preSql(), targetEngine) : List.of();
    List<SqlScript.Statement> post =
        apply ? Hooks.read(transfer.postSql(), targetEngine) : List.of();
    try (Connection sourceReader = source.connections().resolve(transfer.source());
        Connection targetReader = target.connections().resolve(transfer.target());
        Connection writer = apply ? target.connections().resolve(transfer.target()) : null) {
      List<Work> works =
          validate(
              tables, from, to, sourceEngine, targetEngine, sourceReader, targetReader, unmarked);
      for (Work work : works) {
        if (!work.plan.untouched().isEmpty()) {
          out.println(
              work.plan.name()
                  + ": target columns left untouched: "
                  + String.join(", ", work.plan.untouched()));
        }
      }
      if (apply) {
        checkLimits(works, sourceEngine, targetEngine, sourceReader, targetReader);
      }
      HookVariables variables = new HookVariables(targetEngine);
      if (apply) {
        writer.setAutoCommit(true);
        Hooks.run(writer, targetEngine, pre, variables, "pre hook", out);
      }
      if (apply) {
        markReferenced(works, targetEngine, writer);
      }
      // after the pre hook, so that the target is read as it left it
      snapshot(sourceEngine, sourceReader, "source", tables(works, true));
      snapshot(targetEngine, targetReader, "target", tables(works, false));
      if (apply) {
        writer.setAutoCommit(false);
      }
      boolean done = false;
      try {
        for (Work work : works) {
          merge(transfer, work, sourceEngine, targetEngine, sourceReader, targetReader, writer);
          if (work.writer == null || !work.writer.hasDeletes()) {
            report(work, apply);
          }
        }
        // children before their parents
        for (int i = works.size() - 1; i >= 0; i--) {
          Work work = works.get(i);
          if (work.writer != null && work.writer.hasDeletes()) {
            long started = System.nanoTime();
            work.writer.delete();
            work.nanos += System.nanoTime() - started;
            report(work, true);
          }
        }
        done = true;
      } finally {
        if (apply && !done) {
          rollback(writer);
        }
      }
      // the snapshots end before the post hook, which may need the locks they hold
      sourceReader.rollback();
      targetReader.rollback();
      if (apply) {
        writer.setAutoCommit(true);
        Hooks.run(writer, targetEngine, post, variables, "post hook", out);
      }
      long differences = 0;
      long missed = 0;
      for (Work work : works) {
        differences +=
            apply
                ? work.writer.inserted() + work.writer.updated() + work.writer.deleted()
                : work.counts.differences();
        missed += apply ? work.writer.missed() : 0;
      }
      out.println(
          "Transfer "
              + label
              + ": "
              + works.size()
              + " table(s), "
              + differences
              + (apply ? " change(s)" : " difference(s)")
              + (missed > 0 ? ", " + missed + " not applied" : "")
              + " in "
              + Durations.since(start));
      return new Result(differences, missed);
    } catch (SQLException e) {
      throw new ConciliumDbException(
          "database error (SQLState "
              + e.getSQLState()
              + ", error code "
              + e.getErrorCode()
              + ").");
    }
  }

  /**
   * Counts what the transfer would change and fails when a count exceeds its limit (DEC-028). It
   * reads both sides in a snapshot of its own, which ends before the pre hook, and writes nothing,
   * so a failure leaves the target untouched. Without a limit, or with {@code preflight: false},
   * nothing is counted.
   */
  private void checkLimits(
      List<Work> works,
      DatabaseEngine sourceEngine,
      DatabaseEngine targetEngine,
      Connection sourceReader,
      Connection targetReader)
      throws SQLException {
    List<Work> limited = works.stream().filter(w -> w.limits.bounded()).toList();
    if (limited.isEmpty()) {
      return;
    }
    if (!job.preflight()) {
      out.println("Limits not checked: 'preflight' is false in job.yml.");
      return;
    }
    snapshot(sourceEngine, sourceReader, "source", tables(limited, true));
    snapshot(targetEngine, targetReader, "target", tables(limited, false));
    List<String> exceeded = new ArrayList<>();
    for (Work work : limited) {
      TablePlan plan = work.plan;
      Merge.Counts counts;
      try (TableRows from = TableRows.open(sourceReader, plan, sourceEngine, true);
          TableRows to = TableRows.open(targetReader, plan, targetEngine, false)) {
        counts =
            Merge.run(
                plan.name(),
                order(plan, targetEngine),
                plan.uniqueKey(),
                plan.delete(),
                from,
                to,
                (s, t) -> same(plan, s, t),
                new Merge.Changes() {
                  @Override
                  public void insert(Merge.Row row) {}

                  @Override
                  public void update(Merge.Row row, Merge.Row existing) {}

                  @Override
                  public void delete(Merge.Row existing) {}
                });
      }
      String violations =
          work.limits.violations(counts, Math.max(counts.source(), counts.target()));
      if (!violations.isEmpty()) {
        exceeded.add("Table '" + plan.name() + "': " + violations);
      }
    }
    sourceReader.rollback();
    targetReader.rollback();
    if (!exceeded.isEmpty()) {
      throw new ConciliumDbException(
          "limits exceeded, nothing was written to the target: "
              + String.join("; ", exceeded)
              + ".");
    }
  }

  private static KeyOrder order(TablePlan plan, DatabaseEngine targetEngine) {
    return new KeyOrder(
        plan.key().stream()
            .map(i -> targetEngine.keyComparator(plan.columns().get(i).target().type()))
            .toList());
  }

  /** Every table of the transfer is checked on both sides before any row is read. */
  private List<Work> validate(
      TablesConfig tables,
      EnvironmentConfig.DatabaseSettings from,
      EnvironmentConfig.DatabaseSettings to,
      DatabaseEngine sourceEngine,
      DatabaseEngine targetEngine,
      Connection sourceReader,
      Connection targetReader,
      boolean unmarked) {
    List<Work> works = new ArrayList<>();
    for (TablesConfig.Table table : tables.tables()) {
      TableDescription sourceTable =
          describe(
              sourceEngine, sourceReader, tables.sourceSchema(), table.name(), table, "source");
      TableDescription targetTable =
          describe(
              targetEngine,
              targetReader,
              tables.targetSchema(),
              TablePlan.targetName(tables, table),
              table,
              "target");
      if (from.jdbcUrl().equals(to.jdbcUrl())
          && from.username().equals(to.username())
          && Objects.equals(sourceTable.schema(), targetTable.schema())
          && sourceTable.name().equals(targetTable.name())) {
        throw new ConciliumDbException(
            "Table '" + table.name() + "': the source and the target are the same table.");
      }
      works.add(
          new Work(
              TablePlan.of(tables, table, targetEngine, sourceTable, targetTable),
              table.limits().over(target.environment().defaultLimits(unmarked))));
    }
    return works;
  }

  private static TableDescription describe(
      DatabaseEngine engine,
      Connection connection,
      String schema,
      String name,
      TablesConfig.Table table,
      String side) {
    try {
      return engine
          .describe(connection, schema, name)
          .orElseThrow(
              () ->
                  new ConciliumDbException(
                      "Table '"
                          + table.name()
                          + "': '"
                          + (schema == null ? "" : schema + ".")
                          + name
                          + "' does not exist on the "
                          + side
                          + " (or the user cannot see it)."));
    } catch (SQLException e) {
      throw new ConciliumDbException(
          "Table '"
              + table.name()
              + "': describing the "
              + side
              + " failed: "
              + SqlErrors.describe(engine, e)
              + ".");
    }
  }

  private static List<String> tables(List<Work> works, boolean source) {
    List<String> tables = new ArrayList<>();
    for (Work work : works) {
      TablePlan plan = work.plan;
      String schema = source ? plan.sourceSchema() : plan.targetSchema();
      String table = source ? plan.sourceTable() : plan.targetTable();
      tables.add((schema == null ? "" : ReadQuery.quote(schema) + ".") + ReadQuery.quote(table));
    }
    return tables;
  }

  /**
   * Starts the snapshot of one side and checks that it can read every table of the transfer,
   * starting over while it is too early for one of them. No row has been read yet, so starting over
   * loses nothing.
   */
  private static void snapshot(
      DatabaseEngine engine, Connection connection, String side, List<String> tables) {
    try {
      for (int attempt = 1; ; attempt++) {
        engine.beginSnapshot(connection);
        try (Statement statement = connection.createStatement()) {
          for (String table : tables) {
            statement.executeQuery("SELECT 1 FROM " + table + " WHERE 1 = 0").close();
          }
          return;
        } catch (SQLException e) {
          if (attempt == SNAPSHOT_ATTEMPTS || !engine.snapshotTooEarly(e)) {
            throw e;
          }
          connection.rollback();
          Thread.sleep(1000);
        }
      }
    } catch (SQLException e) {
      throw new ConciliumDbException(
          "Unable to start the read-only transaction on the "
              + side
              + ": "
              + SqlErrors.describe(engine, e)
              + ".");
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new ConciliumDbException("Interrupted while starting the read-only transaction.");
    }
  }

  /**
   * Marks the tables whose deletes wait for the end of the transfer (InitiumDb DEC-027, DEC-029): a
   * table that a table of the transfer references through a foreign key the database enforces,
   * without deleting in cascade, since a child row merged later may still reference a row to
   * delete, and a table that references itself, which also gets the guard of its deletes. Keys are
   * read now, after the pre hook, which may have enabled or disabled constraints. The deletes of
   * any other table run in batches as its rows are processed.
   */
  private static void markReferenced(List<Work> works, DatabaseEngine engine, Connection writer)
      throws SQLException {
    String session = writer.getSchema();
    Set<StoredTable> transfer = new HashSet<>();
    for (Work work : works) {
      transfer.add(stored(work, session));
    }
    for (Work work : works) {
      StoredTable table = stored(work, session);
      List<Reference> references = engine.enforcedReferences(writer, table);
      for (Reference reference : references) {
        if (reference.child().equals(table)
            || !reference.cascade() && transfer.contains(reference.child())) {
          work.referenced = true;
        }
      }
      work.guard = unreferenced(table, references);
    }
  }

  private static StoredTable stored(Work work, String session) {
    String schema = work.plan.targetSchema() != null ? work.plan.targetSchema() : session;
    return new StoredTable(schema, work.plan.targetTable());
  }

  /**
   * The condition, on the row deleted as {@link TableWriter#ROW}, that no other row of the table
   * references it through an enforced foreign key of the table to itself; {@code null} when it has
   * none.
   */
  private static String unreferenced(StoredTable table, List<Reference> references) {
    List<String> conditions = new ArrayList<>();
    for (Reference reference : references) {
      if (!reference.child().equals(table)) {
        continue;
      }
      List<String> refers = new ArrayList<>();
      List<String> same = new ArrayList<>();
      for (int i = 0; i < reference.columns().size(); i++) {
        String column = ReadQuery.quote(reference.columns().get(i));
        String referenced = ReadQuery.quote(reference.referenced().get(i));
        refers.add(TableWriter.REF + "." + column + " = " + TableWriter.ROW + "." + referenced);
        // the referenced columns are unique: equal only on the row itself
        same.add(TableWriter.REF + "." + referenced + " = " + TableWriter.ROW + "." + referenced);
      }
      conditions.add(
          "(" + String.join(" AND ", refers) + " AND NOT (" + String.join(" AND ", same) + "))");
    }
    if (conditions.isEmpty()) {
      return null;
    }
    return "NOT EXISTS (SELECT 1 FROM "
        + ReadQuery.quote(table.schema())
        + "."
        + ReadQuery.quote(table.name())
        + " "
        + TableWriter.REF
        + " WHERE "
        + String.join(" OR ", conditions)
        + ")";
  }

  /** Merges one table; with a writer connection, applies the differences. */
  private void merge(
      JobConfig.Transfer transfer,
      Work work,
      DatabaseEngine sourceEngine,
      DatabaseEngine targetEngine,
      Connection sourceReader,
      Connection targetReader,
      Connection writerConnection) {
    long start = System.nanoTime();
    TablePlan plan = work.plan;
    TableWriter writer =
        writerConnection == null
            ? null
            : new TableWriter(writerConnection, targetEngine, plan, err::println);
    work.writer = writer;
    if (writer != null) {
      writer.deferDeletes(work.referenced);
      writer.guard(work.guard);
    }
    KeyOrder order = order(plan, targetEngine);
    try (writer;
        TableRows from = TableRows.open(sourceReader, plan, sourceEngine, true);
        TableRows to = TableRows.open(targetReader, plan, targetEngine, false)) {
      work.counts =
          Merge.run(
              plan.name(),
              order,
              plan.uniqueKey(),
              plan.delete(),
              from,
              to,
              (s, t) -> same(plan, s, t),
              new Merge.Changes() {
                @Override
                public void insert(Merge.Row row) {
                  List<Object> values = converted(plan, row);
                  if (writer != null) {
                    writer.insert(values);
                  }
                  if (differenceReport != null) {
                    differenceReport.add(transfer, plan, "insert", row.key(), List.of());
                  }
                }

                @Override
                public void update(Merge.Row row, Merge.Row existing) {
                  requireUpdatable(plan, row, existing);
                  List<Object> values = converted(plan, row);
                  if (writer != null) {
                    writer.update(values, existing);
                  }
                  if (differenceReport != null) {
                    differenceReport.add(
                        transfer, plan, "update", row.key(), differing(plan, row, existing));
                  }
                }

                @Override
                public void delete(Merge.Row existing) {
                  if (writer != null) {
                    writer.keepDelete(existing);
                  }
                  if (differenceReport != null) {
                    differenceReport.add(transfer, plan, "delete", existing.key(), List.of());
                  }
                }
              });
      if (writer != null) {
        writer.flush();
        if (!work.referenced) {
          writer.delete();
        }
      }
    }
    work.nanos = System.nanoTime() - start;
  }

  /** The values of a source row as the target stores them, also checked by a compare. */
  private static List<Object> converted(TablePlan plan, Merge.Row row) {
    List<Object> values = new ArrayList<>(plan.columns().size());
    for (int i = 0; i < plan.columns().size(); i++) {
      TablePlan.Column column = plan.columns().get(i);
      try {
        values.add(
            Values.toTarget(
                row.values().get(i),
                column.source().type(),
                column.target().type(),
                column.conversion()));
      } catch (ValueException e) {
        throw e.at(plan.name(), column.source().name(), row.number(), "source");
      }
    }
    return values;
  }

  private static boolean same(TablePlan plan, Merge.Row source, Merge.Row target) {
    for (int i = 0; i < plan.columns().size(); i++) {
      if (!plan.columns().get(i).key() && !matches(plan, i, source, target)) {
        return false;
      }
    }
    return true;
  }

  /** The source names of the columns that make a pair of rows an update. */
  private static List<String> differing(TablePlan plan, Merge.Row source, Merge.Row target) {
    List<String> names = new ArrayList<>();
    for (int i = 0; i < plan.columns().size(); i++) {
      if (!plan.columns().get(i).key() && !matches(plan, i, source, target)) {
        names.add(plan.columns().get(i).source().name());
      }
    }
    return names;
  }

  private static boolean matches(TablePlan plan, int i, Merge.Row source, Merge.Row target) {
    TablePlan.Column column = plan.columns().get(i);
    try {
      return Values.matches(
          source.values().get(i),
          column.source().type(),
          target.values().get(i),
          column.target().type(),
          column.conversion());
    } catch (ValueException e) {
      throw e.at(plan.name(), column.source().name(), source.number(), "source");
    }
  }

  /** A difference that no update can remove fails instead of being left silently. */
  private static void requireUpdatable(TablePlan plan, Merge.Row source, Merge.Row target) {
    for (int i = 0; i < plan.columns().size(); i++) {
      TablePlan.Column column = plan.columns().get(i);
      if (!column.key() && !column.updated() && !matches(plan, i, source, target)) {
        throw new ConciliumDbException(
            "Table '"
                + plan.name()
                + "': column '"
                + column.target().name()
                + "' is a GENERATED ALWAYS identity, which cannot be updated, and differs at"
                + " source row "
                + source.number()
                + ".");
      }
    }
  }

  private void report(Work work, boolean apply) {
    Merge.Counts counts = work.counts;
    StringBuilder line =
        new StringBuilder(work.plan.name())
            .append(": ")
            .append(counts.source())
            .append(" source, ")
            .append(counts.target())
            .append(" target: ");
    if (apply) {
      TableWriter writer = work.writer;
      line.append(writer.inserted())
          .append(" inserted, ")
          .append(writer.updated())
          .append(" updated, ")
          .append(writer.deleted())
          .append(" deleted, ");
    } else {
      line.append(counts.inserts())
          .append(" to insert, ")
          .append(counts.updates())
          .append(" to update, ")
          .append(counts.deletes())
          .append(" to delete, ");
    }
    line.append(counts.unchanged()).append(" unchanged");
    if (apply && work.writer.missed() > 0) {
      line.append(", ").append(work.writer.missed()).append(" not applied");
    }
    out.println(line.append(" in ").append(Durations.of(work.nanos)));
  }

  private static void rollback(Connection connection) {
    try {
      connection.rollback();
    } catch (SQLException e) {
      // the failure that stopped the run is the one worth reporting
    }
  }
}
