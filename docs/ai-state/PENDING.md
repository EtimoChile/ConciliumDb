# Pending

States: `OPEN`, `IN_PROGRESS`, `DEFERRED`, `FUTURE`. Remove when resolved.

| ID | Status | Pending | Owner artifact | Next action |
|---|---|---|---|---|
| PEND-005 | OPEN | Distribution and release: assembly, launchers, `DistributionIT`, `release.yml`, CI coverage summary and container jobs (per engine and cross-engine) | `pom.xml`, `src/assembly`, `src/main/dist/bin`, `.github/workflows/` | The four commands run now (`cli/`): add the assembly, launchers and `DistributionIT` for them |
| PEND-006 | OPEN | Settle the README open questions 1 to 5 (diff report file, external sort, checksum mode, per-column declared conversions, more guard rails for protected targets) | `README.md` > Open questions | Owner decides; record each as a DEC |
| PEND-007 | FUTURE | Decide whether ConciliumDb and InitiumDb share a library (secrets, names, hooks, engine profiles) | Both projects' `DECISIONS.md` | The ported foundations (`core/` config, secrets, credentials; `cli/` args) duplicate InitiumDb with other prefixes, as hooks and engine profiles now do: ready to revisit |
