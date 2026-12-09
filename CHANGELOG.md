# Changelog

## Unreleased

- Project bootstrap: governance, licensing and collaboration model of the Etimo projects, Maven project (Java 25) and the initial specification in `README.md`: synchronization of any environment, production included, with protected environments confirmed by `--confirm`; `cdb-diff` exit code `2` on differences; automatic type conversions between columns of different types, into the target's standard form, failing only when a value would lose information.
- Tables may declare optimizer hints for the source (`hint`) and target (`targetHint`) reads.
- `cdb-init` and `cdb-crypt` are available.
- `cdb-diff` and `cdb-sync` are available for Oracle and PostgreSQL, across engines too.
- `cdb-sync` reports an update or delete that affects no row when it happens, goes on, and exits `1` at the end.
