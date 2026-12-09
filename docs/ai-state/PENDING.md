# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | The four commands run now (`cli/`): add the assembly, launchers and `DistributionIT` for them |
| PEND-009 | OPEN | Implement limits on the number of inserts, updates and deletes of each table, verified by a read-only counting pass that runs before the step writes anything; `preflight: false` in `job.yml` turns the pass off (DEC-028) | `core/TableWriter.java`, `core/JobRunner.java`, `core/EnvironmentConfig`, `README.md` | Implement as in DEC-028 and document the `limits` syntax in README > Tables file, Protected environments and Job configuration |
| PEND-010 | OPEN | Implement per-column declared conversions, phase 1: time zone and boolean value map (DEC-027); phase 2: binary and text encoding | `core/TypeConversions.java`, `README.md` > Tables file | Settle the syntax and validation of the declarations |
| PEND-011 | OPEN | Implement the optional `cdb-diff` report file with keys and column names, never values (DEC-024) | `cli/`, `core/`, `README.md` | Settle the option name and the file format |
| PEND-012 | OPEN | Rename "step" to "transfer": a job lists independent units of data, each a source alias and a target alias, not ordered stages (`transfers:` in `job.yml`, instead of `steps:`) | `core/JobConfig.java`, `core/JobRunner.java`, `core/ProjectInitializer.java`, tests, `README.md`, `docs/ai-state/` (DEC-004, DEC-008, DEC-021, DEC-028, PEND-009) | Check first that nothing depends on the order of the steps; record the rename as a DEC (DEC-004 replaced), define a transfer in the README (it reconciles the target with the source, which does not change), and decide whether `steps:` is still read |
