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
 * A job: a directory holding {@code job.yml}, which lists the steps in execution order, each one a
 * source alias and a target alias. The directory defines the job (its name is the directory name)
 * and every other file name is fixed by convention: per step {@code <SOURCE>.<TARGET>.tables.yml}
 * and the optional hooks {@code <SOURCE>.<TARGET>.pre.sql} and {@code <SOURCE>.<TARGET>.post.sql}
 * (DEC-004).
 */
public record JobConfig(String name, Path dir, List<Step> steps) {

  /** Name of the job file inside the job directory. */
  public static final String FILE = "job.yml";

  /**
   * One step of the job, with the conventional paths of its files. The tables file exists (a
   * missing one fails {@link #load}); the hooks may not, and are then skipped.
   */
  public record Step(
      int position, String source, String target, Path tables, Path preSql, Path postSql) {

    /** The step as written in the output: {@code CRM -> CRM_COPY}. */
    public String label() {
      return source + " -> " + target;
    }
  }

  /** The conventional file of a step inside a job directory, e.g. {@code CRM.CRM.pre.sql}. */
  public static Path file(Path jobDir, String source, String target, String suffix) {
    return jobDir.resolve(source + "." + target + suffix);
  }

  /** Source aliases of the job, in step order, without repetitions. */
  public Set<String> sourceAliases() {
    Set<String> aliases = new LinkedHashSet<>();
    steps.forEach(s -> aliases.add(s.source()));
    return aliases;
  }

  /** Target aliases of the job, in step order, without repetitions. */
  public Set<String> targetAliases() {
    Set<String> aliases = new LinkedHashSet<>();
    steps.forEach(s -> aliases.add(s.target()));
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
    JsonNode entries = root.get("steps");
    if (entries == null || !entries.isArray() || entries.isEmpty()) {
      throw new ConciliumDbException("'steps' in " + file + " must be a non-empty list.");
    }
    List<Step> steps = new ArrayList<>();
    for (JsonNode entry : entries) {
      if (!(entry instanceof ObjectNode)) {
        throw new ConciliumDbException("Every entry of 'steps' in " + file + " must be a mapping.");
      }
      String source = YamlFiles.requiredText(entry, "source", file);
      String target = YamlFiles.requiredText(entry, "target", file);
      Names.require(source, "source alias", file.toString());
      Names.require(target, "target alias", file.toString());
      Step step =
          new Step(
              steps.size() + 1,
              source,
              target,
              file(dir, source, target, ".tables.yml"),
              file(dir, source, target, ".pre.sql"),
              file(dir, source, target, ".post.sql"));
      if (!Files.isRegularFile(step.tables())) {
        throw new ConciliumDbException(
            "Tables file not found: "
                + step.tables()
                + " (step "
                + step.position()
                + ", "
                + step.label()
                + ").");
      }
      steps.add(step);
    }
    return new JobConfig(String.valueOf(dir.getFileName()), dir, List.copyOf(steps));
  }
}
