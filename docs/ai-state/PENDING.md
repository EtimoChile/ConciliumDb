# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | The four commands run now (`cli/`): add the assembly, launchers and `DistributionIT` for them |
| PEND-010 | OPEN | Implement per-column declared conversions, phase 1: time zone and boolean value map (DEC-027); phase 2: binary and text encoding | `core/TypeConversions.java`, `README.md` > Tables file | Settle the syntax and validation of the declarations |
| PEND-011 | OPEN | Implement the optional `cdb-diff` report file with table, kind of difference, key values and differing column names, no other values (DEC-024) | `cli/`, `core/`, `README.md` | Settle the option name and the file format, including how key values are written |
