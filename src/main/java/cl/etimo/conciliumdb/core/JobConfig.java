package cl.etimo.conciliumdb.core;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * A job: a directory holding {@code job.yml}, which lists the transfers in execution order, each
 * one a source alias and a target alias. The directory defines the job (its name is the directory
 * name) and every other file name is fixed by convention: per transfer {@code
 * <SOURCE>.<TARGET>.tables.yml} and the optional hooks {@code <SOURCE>.<TARGET>.pre.sql} and {@code
 * <SOURCE>.<TARGET>.post.sql} (DEC-004).
 *
 * @param preflight whether the counting pass that checks the limits runs ({@code preflight} in
 *     {@code job.yml}, default {@code true}, DEC-028)
 */
public record JobConfig(String name, Path dir, List<Transfer> transfers, boolean preflight) {

  /** Name of the job file inside the job directory. */
  public static final String FILE = "job.yml";

  /**
   * One transfer of the job, with the conventional paths of its files. The tables file exists (a
   * missing one fails {@link #load}); the hooks may not, and are then skipped.
   */
  public record Transfer(
      int position, String source, String target, Path tables, Path preSql, Path postSql) {

    /** The transfer as written in the output: {@code CRM -> CRM_COPY}. */
    public String label() {
      return source + " -> " + target;
    }
  }

  /** The conventional file of a transfer inside a job directory, e.g. {@code CRM.CRM.pre.sql}. */
  public static Path file(Path jobDir, String source, String target, String suffix) {
    return jobDir.resolve(source + "." + target + suffix);
  }

  /** Source aliases of the job, in transfer order, without repetitions. */
  public Set<String> sourceAliases() {
    Set<String> aliases = new LinkedHashSet<>();
    transfers.forEach(s -> aliases.add(s.source()));
    return aliases;
  }

  /** Target aliases of the job, in transfer order, without repetitions. */
  public Set<String> targetAliases() {
    Set<String> aliases = new LinkedHashSet<>();
    transfers.forEach(s -> aliases.add(s.target()));
    return aliases;
  }

  /** Loads and checks the job in {@code jobDir}; fails naming the file and the problem. */
  public static JobConfig load(Path jobDir) {
    Path dir = jobDir.toAbsolutePath().normalize();
    if (!Files.isDirectory(dir)) {
      throw new ConciliumDbException(
          "Job directory not found: "
              + dir
              + " (a job is a directory that contains "
              + FILE
              + ").");
    }
    Path file = dir.resolve(FILE);
    ObjectNode root = YamlFiles.readObject(file, "Job file");
    YamlFiles.requireVersion(root, file);
    rejectRenamedKey(root, file);
    JsonNode entries = root.get("transfers");
    if (entries == null || !entries.isArray() || entries.isEmpty()) {
      throw new ConciliumDbException("'transfers' in " + file + " must be a non-empty list.");
    }
    List<Transfer> transfers = new ArrayList<>();
    for (JsonNode entry : entries) {
      if (!(entry instanceof ObjectNode)) {
        throw new ConciliumDbException(
            "Every entry of 'transfers' in " + file + " must be a mapping.");
      }
      String source = YamlFiles.requiredText(entry, "source", file);
      String target = YamlFiles.requiredText(entry, "target", file);
      Names.require(source, "source alias", file.toString());
      Names.require(target, "target alias", file.toString());
      Transfer transfer =
          new Transfer(
              transfers.size() + 1,
              source,
              target,
              file(dir, source, target, ".tables.yml"),
              file(dir, source, target, ".pre.sql"),
              file(dir, source, target, ".post.sql"));
      if (!Files.isRegularFile(transfer.tables())) {
        throw new ConciliumDbException(
            "Tables file not found: "
                + transfer.tables()
                + " (transfer "
                + transfer.position()
                + ", "
                + transfer.label()
                + ").");
      }
      transfers.add(transfer);
    }
    JsonNode preflight = root.get("preflight");
    if (preflight != null && !preflight.isBoolean()) {
      throw new ConciliumDbException("'preflight' in " + file + " must be true or false.");
    }
    return new JobConfig(
        String.valueOf(dir.getFileName()),
        dir,
        List.copyOf(transfers),
        preflight == null || preflight.asBoolean());
  }

  /** {@code transfers} was called {@code steps}: say so instead of reporting a missing list. */
  static void rejectRenamedKey(ObjectNode root, Path file) {
    if (root.has("steps")) {
      throw new ConciliumDbException(
          "'steps' in " + file + " is now called 'transfers' (DEC-029): rename the key.");
    }
  }
}
