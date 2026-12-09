# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | The four commands run now (`cli/`): add the assembly, launchers and `DistributionIT` for them |
| PEND-009 | OPEN | Implement limits on the number of inserts, updates and deletes of a step, verified by a read-only counting pass that runs before the step writes anything; a `job.yml` option turns the pass off (DEC-028) | `core/TableWriter.java`, `core/JobRunner.java`, `README.md` | Settle the syntax of the limits per table and kind (absolute number, percentage of `max(source rows, target rows)`, or both, and `unlimited`), where the defaults are declared (job or protected environment), the `job.yml` option, whether there is also a limit per step, counts before or after the pre hook, and how the limit is enforced when the pass is off |
| PEND-010 | OPEN | Implement per-column declared conversions, phase 1: time zone and boolean value map (DEC-027); phase 2: binary and text encoding | `core/TypeConversions.java`, `README.md` > Tables file | Settle the syntax and validation of the declarations |
| PEND-011 | OPEN | Implement the optional `cdb-diff` report file with keys and column names, never values (DEC-024) | `cli/`, `core/`, `README.md` | Settle the option name and the file format |
