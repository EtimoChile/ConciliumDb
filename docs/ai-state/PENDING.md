# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-003 | OPEN | Engine contract and canonical value model: key order, row locator, value reading/binding, target storage rules, exact type conversions and hint placement (DEC-006, DEC-007, DEC-016, DEC-017) for Oracle and PostgreSQL | `db/`, `db/oracle`, `db/postgresql`, `core` value model | Start from InitiumDb `db/KeyOrder`; per-engine key order integration test, then the cross-engine one; `TypeConversionTest` for the matrix |
| PEND-004 | OPEN | Merge, `cdb-diff` (exit `2`), then `cdb-sync` with protected environments, batches, deferred deletes, locator checks and hooks (DEC-005, DEC-008, DEC-009, DEC-014, DEC-015) | `core/`, `cli/`, tests | Parse and validate the tables file (`JobConfig` only checks it exists); implement the merge against in-memory streams (`MergeTest`), then `cdb-diff`, then the apply with the protected-environment check (`EnvironmentConfig.protectedEnvironment`) |
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | `cdb-init` and `cdb-crypt` run now (`cli/CdbInit`, `cli/CdbCrypt`): add the assembly, launchers and `DistributionIT` for them |
| PEND-006 | OPEN | Settle the README open questions 1 to 5 (diff report file, external sort, checksum mode, per-column declared conversions, more guard rails for protected targets) | `README.md` > Open questions | Owner decides; record each as a DEC |
| PEND-007 | FUTURE | Decide whether ConciliumDb and InitiumDb share a library (secrets, names, hooks, engine profiles) | Both projects' `DECISIONS.md` | The ported foundations (`core/` config, secrets, credentials; `cli/` args) duplicate InitiumDb with other prefixes: revisit after PEND-004 |
