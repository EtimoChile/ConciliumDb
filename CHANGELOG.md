# Changelog

## 0.3.0 - 2026-12-12

- `cdb-sync` runs the deletes of a table in batches as it merges it, and defers them to the end of the transfer only when an enforced foreign key references the table from the transfer or from itself.

## 0.2.0 - 2026-12-10

- **Breaking.** Environment variables name the environment and the alias: `CDB_<ENV>_<ALIAS>_ENGINE`, `_URL`, `_USER` and `_PASSWORD`, and `CDB_<ENV>_PROTECTED`. They replace `CDB_<ALIAS>_*`, `CDB_SOURCE_*`, `CDB_CREDENTIAL_<NAME>` and `CDB_PROTECTED`; a leftover `CDB_PROTECTED` fails.
- **Breaking.** The `credential` field of the environment file is gone and now fails: the password of a database is looked up by its alias, in the secrets file of its environment.
- **Breaking.** Environment names are lower-case letters and digits, starting with a letter.

## 0.1.0 - 2026-12-10

- Project bootstrap: governance, licensing and collaboration model of the Etimo projects, Maven project (Java 25) and the initial specification in `README.md`: synchronization of any environment, production included, with protected environments confirmed by `--confirm`; `cdb-diff` exit code `2` on differences; automatic type conversions between columns of different types, into the target's standard form, failing only when a value would lose information.
- Tables may declare optimizer hints for the source (`hint`) and target (`targetHint`) reads.
- `cdb-init` and `cdb-crypt` are available.
- `cdb-diff` and `cdb-sync` are available for Oracle and PostgreSQL, across engines too.
- `cdb-sync` limits the inserts, updates and deletes of each table (`limits` in the tables file, defaults in a protected environment), checking them with a read-only counting pass before anything is written; `preflight: false` in `job.yml` turns the pass off. A target database without the `CDB_UNPROTECTED` marker for its environment is protected automatically. A protected environment or database limits the changes of each table by default (deletes 10%, inserts and updates 50%) unless a limit or `unlimited` says otherwise.
- `cdb-diff --report <path>` writes a CSV file with the table, the kind of difference, the key of the row and the names of the differing columns, and no other values.
- Columns may declare a conversion in the tables file (`conversions`): a `timeZone` between timestamps with and without one, a `boolean` value map between a boolean and text, or an `encoding` (`hex`, `base64`, `utf-8`) between binary and text.
- `cdb-sync` reports an update or delete that affects no row when it happens, goes on, and exits `1` at the end.
- The commands are distributed as a folder with launchers (`.zip` and `.tar.gz`); JDBC drivers are not included.
- Database errors never show a PostgreSQL message, which may quote a row value; errors of the statement are named by their code.
