# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | The four commands run now (`cli/`): add the assembly, launchers and `DistributionIT` for them |
| PEND-009 | OPEN | Implement the maximum number of deletes per table (DEC-028) | `core/TableWriter.java`, `core/JobRunner.java`, `README.md` | Settle the tables-file syntax, the percentage option and the default for protected environments; settle how the limit applies when the target has no active foreign keys and deletes need no deferral (DEC-028): count while deleting and stop on reaching the limit, or force the deferral whenever a limit is set |
| PEND-010 | OPEN | Implement per-column declared conversions, phase 1: time zone and boolean value map (DEC-027); phase 2: binary and text encoding | `core/TypeConversions.java`, `README.md` > Tables file | Settle the syntax and validation of the declarations |
| PEND-011 | OPEN | Implement the optional `cdb-diff` report file with keys and column names, never values (DEC-024) | `cli/`, `core/`, `README.md` | Settle the option name and the file format |
