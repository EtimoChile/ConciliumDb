# Current state

- Project bootstrapped from InitiumDb's model: governance and licensing (DEC-002), constitution `AGENTS.md`, test prompts, state files, `.github/` (CODEOWNERS, issue and PR templates, `ci.yml` with the `quality` job only).
- `README.md` holds the initial specification (DEC-003 to DEC-017: production allowed behind protected environments, `cdb-diff` exit `2`, exact type conversions, per-side read hints); nothing is implemented yet. Open questions are listed in `README.md` > "Open questions".
- Maven project `cl.etimo:conciliumdb:0.1.0-SNAPSHOT`, Java 25, Jackson, plain JDBC (no DBUnit, DEC-013); drivers `provided`; Spotless (google-java-format 1.28.0), `-Xlint:all -Werror`, JaCoCo; opt-in test profiles `oracle-integration`, `postgresql-integration`, `cross-engine-integration`. Packages `core`, `db`, `cli` hold only `package-info.java`.
- Public GitHub repository `EtimoChile/ConciliumDb`: default branch `development`; `development` and `main` protected (required check `quality`, strict; one approving review; no force pushes or deletions; admins not enforced); Discussions and private vulnerability reporting enabled.
