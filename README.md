# ConciliumDb

**Compare and synchronize tables between relational databases, across engines, with one ordered pass over both sides.**

A job lists the tables to synchronize, and ConciliumDb processes them one after another. For each one it reads a selected scope of rows from the source table and from its target table, both ordered by the same key, and merges the two streams as Java's merge algorithm does: each step compares the current key of each side and moves forward on one or both. A key present only in the source becomes an `INSERT`, a key present on both sides with different values an `UPDATE`, and a key present only in the target a `DELETE`, when deletes are enabled. `cdb-diff` reports those differences without writing anything; `cdb-sync` applies them. The source and the target may be different engines (Oracle and PostgreSQL to start with), and a column outside the key may have a different data type on each side.

ConciliumDb may synchronize **any environment, production included**. Environments marked as protected need an explicit confirmation on every run (see [Protected environments](#protected-environments)). It does not create tables, schemas or other objects, does not change what values mean, and does not replicate changes continuously.

> **Project status:** 0.x, available for download from the [latest release](https://github.com/EtimoChile/ConciliumDb/releases/latest). This README is the contract; behavior and configuration may change between 0.x releases (see [`CHANGELOG.md`](CHANGELOG.md)). ConciliumDb is a sibling of [InitiumDb](https://github.com/EtimoChile/InitiumDb) and reuses its design criteria, configuration model, secrets handling and SQL hooks.

## Overview

- **One pass, constant memory.** Both tables are read as streams ordered by key and never held in memory, whatever their size. The merge does work proportional to the rows read, with no lookups per row.
- **Diff before you sync.** `cdb-diff` runs the same merge as `cdb-sync` and reports what would change, table by table, without writing.
- **Across engines.** Keys are ordered in a binary order that every supported engine can produce and that a Java comparator reproduces, so an Oracle stream and a PostgreSQL stream can be merged with each other.
- **Values are compared as the target would store them.** A source value is converted to what the target column would hold before it is compared, so engine differences (Oracle's `''` as `NULL`, `CHAR` padding, `1` and `1.00`) do not show up as false differences.
- **Columns may change type, keys excepted.** A column stored as `NUMBER(1)` on one side and `boolean` on the other, or as a number in one and text in the other, is converted automatically into the target's standard form, as long as the conversion keeps the value. [Key columns](#key-order) are never converted, so that both sides sort the same way.
- **Nothing changes silently.** Where the target would round, truncate or replace a value, or a conversion would lose information, ConciliumDb fails instead of writing it.
- **Only what differs is written.** Equal rows are left untouched; a second run on a synchronized target writes nothing.
- **Logical and physical configuration are separate.** A job references logical database aliases; environment configuration maps them to JDBC connections.
- **Passwords stay outside the job.** They are resolved at runtime, for manual and scheduled runs alike.
- **Fail simply.** On error, report the failure and return exit code `1`. There is no checkpoint or resume; re-running the command converges.

## How the merge works

For each table, ConciliumDb opens two ordered streams with the same scope and compares them key by key:

```mermaid
flowchart LR
    S[("Source<br/>ORDER BY key")] --> M{"Compare<br/>keys"}
    T[("Target<br/>ORDER BY key")] --> M
    M -- "source &lt; target" --> I["INSERT<br/>source row"]
    M -- "equal, values differ" --> U["UPDATE<br/>target row"]
    M -- "equal, values equal" --> N["unchanged"]
    M -- "source &gt; target" --> D["DELETE target row<br/>(only with delete: true)"]
```

```text
s = next(source); t = next(target)
while s or t:
    if t is none or (s and key(s) < key(t)):   insert(s);           s = next(source)
    elif s is none or key(s) > key(t):          delete(t) if delete; t = next(target)
    else:                                       update(s, t) if values differ
                                                s = next(source); t = next(target)
```

- **Scope.** Both sides are read with `SELECT <columns> FROM <table> [WHERE <where>] ORDER BY <key>`. The scope decides what a delete can reach: with `delete: true`, a target row inside the scope that the source does not have is deleted; rows outside the scope are never read and never touched.
- **Duplicate keys.** When the key is not unique (a declared `key` on a table without a primary key), rows with the same key form a group on each side. Rows identical on both sides are matched first and left alone; the remaining pairs become updates, extra source rows inserts and extra target rows deletes (with `delete: true`).
- **Row locator.** The target is read with its row locator (`ROWID` on Oracle, `ctid` on PostgreSQL), and every `UPDATE` and `DELETE` addresses the row by that locator and also checks the key values read with it. Tables without a primary key can therefore be synchronized when a `key` is declared.
- **Order check.** Both streams are checked to be strictly ordered under the comparator while they are read (non-decreasing for a declared non-unique key). An inversion means the database did not sort the way the comparator expects; the table fails naming the side, so a wrong order can never become wrong deletes.

## Scope and design principles

1. **Any environment, with guard rails.** Production may be a source or a target. `cdb-diff` writes nothing and is the way to review a synchronization before running it; an environment declared `protected` is written only with `--confirm` naming it. A YAML environment label is not a security boundary: restricted database accounts and independently verified connection settings remain the real protection.
2. **Four executables only.** `cdb-diff` and `cdb-sync` operate on data; `cdb-init` and `cdb-crypt` set up configuration and local secrets.
3. **Sequential execution.** No parallelism or dependency graph. The author of the job controls the order of transfers and tables.
4. **No database installation.** No ConciliumDb tables, triggers, logs, locks, users, roles, grants, sequences or other objects are created. Target tables must already exist.
5. **No automatic recovery.** No persisted execution state or resume-from-checkpoint logic. A synchronization is idempotent: re-running it finishes what a failed run left.
6. **Database-enforced integrity.** Existing foreign keys and constraints remain authoritative. If a change violates a constraint, the target database reports an error and the command fails.
7. **Minimal privilege.** `cdb-diff` needs `SELECT` on both sides; `cdb-sync` needs `SELECT` on the source and `SELECT`, `INSERT`, `UPDATE` (and `DELETE` for tables with `delete: true`) on the target, plus what its SQL hooks require.
8. **Conversion, not transformation.** A value may change type when the conversion keeps it whole (see [Type conversions](#type-conversions)); its meaning never changes. The only recodings are those [declared per column](#declared-conversions), such as `'Y'`/`'N'` into `true`/`false`; other recodings, masking, splitting or joining columns belong in SQL hooks or in a view the source reads.
9. **Not a replication tool.** No change data capture, no continuous synchronization, no conflict resolution between two writers: the source wins, once, when the command runs.

## Installation

Download the [latest release](https://github.com/EtimoChile/ConciliumDb/releases/latest). It unpacks to this layout:

```text
conciliumdb/
  bin/      cdb-diff, cdb-sync, cdb-init, cdb-crypt          (shell scripts)
            cdb-diff.cmd, cdb-sync.cmd, ...                  (Windows)
  lib/      conciliumdb jar and its runtime jars (no JDBC drivers)
  drivers/  empty; put your JDBC driver jars here
```

Each release attaches `conciliumdb-<version>-dist.zip`, `conciliumdb-<version>-dist.tar.gz` and `SHA256SUMS`. The archive unpacks to a folder named `conciliumdb`, without the version. The launchers use `JAVA_HOME` when it is set and otherwise `java` from the `PATH`; Java 25 or later is required. Extra JVM options can be passed in `CDB_JAVA_OPTS`. JDBC drivers are not distributed: copy the driver of each engine you use into `drivers/`. A cross-engine job needs both drivers.

`mvn package` builds the same distribution under `target/`; see [`DEVELOPMENT.md`](DEVELOPMENT.md).

## Commands

```bash
cdb-diff --job path/to/jobs/crm-to-qa --environment qa [--source-environment dev] [--config-dir dir] [--report differences.csv]
cdb-sync --job path/to/jobs/crm-to-qa --environment qa [--source-environment dev] [--config-dir dir] [--confirm qa]
cdb-init --job path/to/jobs/crm-to-qa --environment qa --pair CRM:CRM [--pair oracle:GL:postgresql:GL ...] [--source-environment dev] [--config-dir dir]
cdb-crypt --environment qa [--job path/to/jobs/crm-to-qa] [--config-dir dir]
```

`--environment` selects `<environment>.yml` in the configuration directory, which is `~/.conciliumdb` unless `--config-dir` is given; target aliases are resolved there. `--source-environment` selects the environment of the source aliases and defaults to `--environment`, so the same logical database can be synchronized from one environment to another (`CRM` in `dev` to `CRM` in `qa`).

Every command accepts `--help` (or `-h`) and `--version`; both write to standard output and exit with code 0 without touching any file.

### `cdb-diff`

1. Read the job definition and the environment configurations.
2. Resolve the connection of each source and target alias, password included.
3. Validate every table of the transfer (below) before reading any row.
4. Merge each table in its declared order and count the differences.
5. Exit successfully only if every table was compared.

`cdb-diff` never writes to either database and runs no SQL hooks. It converts every value that `cdb-sync` would write, so a value that would be [altered](#comparing-values) fails `cdb-diff` too; what only the target can reject, such as a constraint, shows up in `cdb-sync`. It reports, per table, the rows read on each side and how many would be inserted, updated, deleted and left unchanged, followed by a line per transfer:

```text
CUSTOMER: 12000 source, 11998 target: 3 to insert, 5 to update, 1 to delete, 11992 unchanged in 1.84 s
Transfer CRM (dev) -> CRM (qa) 1 of 2: 2 table(s), 9 difference(s) in 2.31 s
```

`cdb-diff` exits with `0` when every table is in sync, `2` when it finds at least one difference, and `1` on any failure, so a scheduler or a script can use it as a check (`cdb-diff ... || [ $? -eq 2 ]` tolerates differences, plain `cdb-diff ...` requires none). It prints counts only, never values or keys.

#### Difference report

`--report <path>` also writes which rows differ to a CSV file (UTF-8, RFC 4180), one line per difference counted:

```text
source,target,table,difference,key,columns
CRM,CRM,CUSTOMER,insert,"{""ID"":""1041""}",[]
CRM,CRM,CUSTOMER,update,"{""ID"":""1007""}","[""EMAIL"",""STATUS""]"
CRM,CRM,CUSTOMER,delete,"{""ID"":""993""}",[]
```

- `source` and `target` are the aliases of the transfer, `table` the source table, and `difference` is `insert`, `update` or `delete`.
- `key` is a JSON object from each key column, by its source name, to its value as the target stores it: a string, or `null` for `NULL`. Numbers are written without exponent, dates and times in ISO 8601 (`2026-01-31T00:00`, with `Z` for a timestamp with time zone) and binary values in hexadecimal. With a declared key that is not unique, it names a group of rows, not one row.
- `columns` is a JSON array of the source names of the columns that differ in an update, and empty otherwise.
- No other value is written: the file holds keys, never the values of other columns.

The file is written only when `--report` is given, and only to that path: `cdb-diff` never overwrites a file, so it fails before reading when the path exists or cannot be created, and a run that fails removes the report. A process that is killed or interrupted cannot remove it: a report is complete only when `cdb-diff` printed its closing `Report:` line. Keys can be personal data: protect the file as the data it describes, and delete it when it is no longer needed. On POSIX file systems it is created readable by its owner only; on others it takes the permissions of its directory.

### `cdb-sync`

1. Read the job definition and the environment configurations.
2. Resolve the connection of each source and target alias, password included.
3. Process the job's transfers sequentially. For each transfer: validate every table, run the optional hook `<SOURCE>.<TARGET>.pre.sql` on the target, merge and apply each table in declared order, run deferred deletes (only those of tables that an enforced foreign key references from the transfer), then run the optional hook `<SOURCE>.<TARGET>.post.sql` on the target.
4. Exit successfully only if every transfer completes and every update and delete changed its row (see [Applying changes](#applying-changes)).

Before anything is read, `cdb-sync` refuses to run when a target environment is [protected](#protected-environments) and `--confirm` does not name it.

The output has the same shape as `cdb-diff`, in the past tense (`3 inserted, 5 updated, 1 deleted`), plus the statements run by each hook. The counts are the rows the target reports as changed.

### Validation

Before the pre hook of a transfer runs, every table of the transfer is checked on both sides, and the first problem fails the transfer naming the table and the reason:

- the table exists on both sides (after [name mapping](#names-across-engines));
- every source column has a target column, and every pair of columns has the same type family, an [automatic conversion](#type-conversions) or a [declared](#declared-conversions) one;
- every declared conversion names a synchronized, non-key source column whose pair of types it applies to;
- the key (the declared `key`, or the source's primary key) exists on both sides, has supported key types (see [Key order](#key-order)), has the same type family on both sides and is not nullable on the target unless declared;
- a table without a primary key on the source declares a `key`;
- no key column is computed by the target, since it could not be given the source's value;
- `hint` and `targetHint` do not contain `/*` or `*/`;
- the source and the target are not the same table of the same database (same JDBC URL, user, schema and table).

Target columns that the source does not have are left untouched by updates and take their default on inserts; they are listed once in the output. Computed columns of the target (PostgreSQL `GENERATED ALWAYS AS (...) STORED`, Oracle virtual columns) are never written.

## Job configuration

A job is a directory: `--job` names it and its name is the job name. It holds a `job.yml` and, for each transfer, files whose names are fixed by convention.

```text
jobs/
  crm-to-qa/                 # the directory is the job
    job.yml
    CRM.CRM.tables.yml
    CRM.CRM.pre.sql
    CRM.CRM.post.sql
    GL.GL_COPY.tables.yml
```

`job.yml` lists the transfers. A transfer is independent of the others: it has its own tables file, connections, snapshot, hooks and limits, and the order in the file only fixes the order of execution and of the log.

```yaml
version: 1
preflight: true        # optional, default true: see "Limits" in the tables file
transfers:
  - source: CRM
    target: CRM
  - source: GL
    target: GL_COPY
```

`preflight: false` turns off the counting pass that checks the limits (see [Limits](#limits)) for the whole job, not for any one transfer; the limits are then not checked and `cdb-sync` prints `Limits not checked` for each transfer that has some. It must be `true` or `false`.

Each transfer pairs a source alias with a target alias and reconciles the target with the source, which does not change. The key was called `steps` before: a `job.yml` that still has it fails, naming `transfers`. For each transfer the job directory holds:

| File | Used by | Purpose |
| --- | --- | --- |
| `<SOURCE>.<TARGET>.tables.yml` | both | schemas, ordered tables, scope, key and options |
| `<SOURCE>.<TARGET>.pre.sql` | `cdb-sync` | optional hook run on the target before the tables; absent or empty runs nothing |
| `<SOURCE>.<TARGET>.post.sql` | `cdb-sync` | optional hook run on the target after the deferred deletes; absent or empty runs nothing |

Aliases cannot contain `.`, so the file names are never ambiguous. A missing tables file fails the job.

### Tables file

Example `CRM.CRM.tables.yml`, from Oracle to PostgreSQL:

```yaml
source:
  schema: CRM_OWNER
target:
  schema: crm
  nameCase: lower
tables:
  - name: CUSTOMER
    where: STATUS = 'ACTIVE'
    hint: PARALLEL(4)
    targetHint: Set(work_mem "256MB")
    delete: true
  - name: ACCOUNT
    where: CUSTOMER_ID IN (SELECT CUSTOMER_ID FROM CUSTOMER WHERE STATUS = 'ACTIVE')
    targetWhere: customer_id IN (SELECT customer_id FROM customer WHERE status = 'ACTIVE')
    delete: true
  - name: AUDIT_EVENT
    key: [EVENT_TIME, EVENT_TYPE]
  - name: PRODUCT
    targetName: product_catalog
    columns:
      DESCRIPTION: description_text
    exclude: [INTERNAL_NOTES]
```

Per table:

| Field | Default | Meaning |
| --- | --- | --- |
| `name` | required | source table, exactly as in the data dictionary |
| `targetName` | `name`, after `nameCase` | target table |
| `where` | none: whole table | condition on the source (subqueries allowed), sent as written |
| `targetWhere` | `where` | condition on the target; give it when the target needs other names or another dialect |
| `hint` | none | optimizer hint for the source read, without the `/*+ */` delimiters |
| `targetHint` | none (not inherited from `hint`) | optimizer hint for the target read, without the `/*+ */` delimiters |
| `key` | source primary key | ordered list of source columns that identify a row; required for a table without a primary key |
| `delete` | `false` | delete target rows of the scope that the source does not have |
| `columns` | none | map of source column to target column, for names that `nameCase` does not produce |
| `exclude` | none | source columns not synchronized (neither compared nor written) |
| `limits` | none | most inserts, updates and deletes `cdb-sync` may apply to the table: see [Limits](#limits) |
| `conversions` | none | map of source column to a [declared conversion](#declared-conversions) |

An unknown field fails the file, so that a misspelled option is never silently ignored.

`where` and `targetWhere` must select the same logical scope. ConciliumDb cannot check that: a narrower target scope hides target rows from deletes, and a wider one makes them deletable. Free `SELECT` statements are not accepted: the row locator and the key order cannot be added reliably to an arbitrary query. To synchronize the result of a join or an expression, read it from a view on the source.

`hint` and `targetHint` are sent as written inside a `/*+ ... */` comment on the read of their side; the engine decides where the comment goes: right after `SELECT` on Oracle, and before the statement on PostgreSQL, where it takes effect only if the [pg_hint_plan](https://github.com/ossc-db/pg_hint_plan) extension is loaded (otherwise it is an ordinary comment). They apply only to the reads, never to the inserts, updates and deletes on the target. `targetHint` does not default to `hint`, because a hint is specific to one engine and one database's plan. A hint that contains `/*` or `*/` fails validation. ConciliumDb does not check a hint's meaning: Oracle silently ignores an invalid hint and pg_hint_plan only reports it as a message, so look at the plan to confirm it is used. A hint changes how rows are read, never which rows: the scope is `where`/`targetWhere` and the order is the key order, which every stream is checked against.

The order of `tables` is significant: inserts and updates are applied table by table in that order (parents before children), deletes in the reverse order at the end of the transfer.

### Limits

A wrong `where`, an empty source or swapped environments make inserts and updates as harmful as deletes, so `limits` bounds each kind of change of a table:

```yaml
tables:
  - name: CUSTOMER
    delete: true
    limits:
      inserts: unlimited          # a first load into an empty target
      updates: 5%                 # of the larger of the source and target rows in scope
      deletes: {max: 100, percent: 5}   # both must hold
```

Each of `inserts`, `updates` and `deletes` is optional (a kind without a limit is not checked) and is a number of rows (`100`, `0` allows none), a percentage between 0 and 100 (`5%`), both (`{max: 100, percent: 5}`, and each must hold) or `unlimited`. The percentage is of `max(source rows, target rows)` within the scope of `where` and `targetWhere`, the same base for every kind, so an empty source (all deletes) and an empty target (all inserts) both reach 100%. Unknown kinds or fields fail the file.

When a limit applies, `cdb-sync` first runs a read-only counting pass, in a snapshot of its own that ends before the pre hook: it counts what `cdb-diff` would find, without writing. If a count exceeds its limit the transfer fails (exit `1`) before anything is written, naming the table, the kind, the count and the limit, never keys or values; earlier transfers stay committed. Otherwise the transfer is applied as usual. The pass reads both sides twice, and the counts describe the target before any hook: what a hook changes is not limited. Without any limit no pass runs, and `cdb-diff` never checks limits. `preflight: false` in `job.yml` turns the pass off.

A protected environment can declare default limits, see [Protected environments](#protected-environments).

### Names across engines

Fields that name objects (`schema`, `name`, `targetName`, keys of `columns` and `conversions`, `key`, `exclude`) are written **exactly as in the data dictionary**, with the same case, and are double-quoted in the generated SQL. `where`, `targetWhere`, `hint`, `targetHint` and hooks are SQL sent unchanged, so the engine's own case and quoting rules apply.

Because Oracle stores unquoted names in upper case and PostgreSQL in lower case, `target.nameCase` maps source names to target names when no explicit name is given: `exact` (default), `lower` or `upper`. It applies to the target table name and to every target column name; `targetName` and `columns` override it. A mapping that makes two source columns land on the same target column fails validation.

## Key order

The merge needs both streams in the same order, and it needs to know that order in Java. ConciliumDb therefore never relies on the database's linguistic collation. It defines one canonical order per key type, and each engine supplies the `ORDER BY` expression that produces it:

| Key type | Canonical order | Oracle `ORDER BY` | PostgreSQL `ORDER BY` |
| --- | --- | --- | --- |
| Text | Unicode code points (the byte order of UTF-8) | `NLSSORT(k, 'NLS_SORT=BINARY')` on an `AL32UTF8` database character set | `k COLLATE "C"` on a UTF-8 database |
| Exact number | numeric value (`1` = `1.00`) | `k` | `k` |
| Date and timestamp without time zone | local date-time | `k` | `k` |
| Timestamp with time zone | instant | `SYS_EXTRACT_UTC(k)` | `k` |
| Binary (`RAW`, `bytea`) | unsigned bytes, shorter prefix first | `k` | `k` |
| `NULL` | first | `NULLS FIRST` | `NULLS FIRST` |

- On Oracle `''` is `NULL`; a key value that is `''` in a PostgreSQL source sorts with the `NULL`s when the target is Oracle, because the comparison uses the target's view of the value (see [Comparing values](#comparing-values)). An Oracle `CHAR` key compares blank-padded, as Oracle does; a PostgreSQL `char(n)` key ignores its trailing blanks, as PostgreSQL does (a trailing tab or line break stays significant in both).
- A database whose character set does not sort in code point order under its binary sort (for example an Oracle single-byte set such as `WE8MSWIN1252`) cannot produce the canonical order for text keys: validation fails for such text keys. Oracle `NCHAR` and `NVARCHAR2` keys fail for the same reason: the national character sets (`AL16UTF16`, `UTF8`) sort characters outside the Basic Multilingual Plane in UTF-16 order, not code point order. Supporting them needs an external sort, which is not implemented (see [Planned and deferred](#planned-and-deferred)).
- Binary floating point, booleans, LOBs, intervals, `uuid`, `json`, arrays and other engine-specific or object types cannot be key columns, nor can Oracle text keys longer than the `NLSSORT` limit of 2000 bytes (`DATA_LENGTH`).
- Key columns are never converted: a key must have the same type family on both sides, because a number and its text sort differently (`9` < `10`, but `'10'` < `'9'`) and the two streams would not be in the same order.
- The order check of [How the merge works](#how-the-merge-works) guards every stream: an engine that does not deliver the canonical order fails the table instead of producing wrong inserts and deletes.

## Comparing values

Each column pair is compared in a canonical value model, after converting the source value **to what the target column would store**:

- **Text** compares by code points. Trailing blanks of `CHAR` columns are not significant, but an all-blank value is not an empty one. A value longer than a PostgreSQL `varchar(n)` fails, as PostgreSQL would silently drop its excess trailing blanks. On an Oracle target, `''` (and an empty `RAW`) is `NULL`; an empty `CLOB`, `NCLOB` or `BLOB` stays an empty LOB, distinct from `NULL`. Text that the target's character set cannot represent fails the table (it would be stored as a replacement character): on Oracle, a Unicode character set (`AL32UTF8`, `UTF8`, `AL16UTF16`) holds every character and the known single-byte sets (`WE8MSWIN1252`, `WE8ISO8859P1` and the like) are checked value by value, while a text column in any other character set fails validation; PostgreSQL rejects such a character on its own.
- **Exact numbers** compare by value, so `1` and `1.00` are equal. A value with more digits than the target's precision or scale fails the table (the target would round it); an Oracle `NUMBER` without precision keeps 38 significant digits. Zero fits every exact column. A PostgreSQL `numeric` `NaN` or infinity, which no Oracle `NUMBER` and no exact number holds, fails the table when read.
- **Binary floating point** compares bit for bit, with every `NaN` equal to `NaN`. A float copied to an exact column is converted through its shortest decimal form and must fit as above.
- **Dates and timestamps without time zone** compare as local date-times, never through the JVM's time zone. A time of day or a fraction of a second that the target type cannot hold (Oracle `DATE` has no fraction, PostgreSQL `date` no time) fails the table unless it is zero.
- **Timestamps with time zone** compare as instants.
- **Binary values** compare byte for byte.
- **LOBs** (Oracle `CLOB`, `NCLOB`, `BLOB`) are compared by streaming both values chunk by chunk, in bounded memory. PostgreSQL `text` and `bytea` are ordinary columns, read whole.- **`NULL`** equals only `NULL`.

When the two columns have different types, the source value is first [converted](#type-conversions) to the target's type. When one of the two is text, the comparison then happens in the other side's family, as Oracle compares a `NUMBER` with a `VARCHAR2`: a target text `'1.20'` already holds a source number `1.2`, and is left as it is; a target text that is not a value of that family (`'abc'` against a number) is a difference.

The rule in all cases: **no silent alteration**. Where the target would accept a value but change it (rounding, truncation of a fraction, character replacement), or a conversion would lose information, ConciliumDb fails the table, naming the table, the column and the position of the row, never the value. Where the target rejects a value on its own (a text longer than the column, a constraint), the target's error is reported. In both cases the batches committed before stay committed.

### Type conversions

Types are grouped in families:

| Family | Oracle | PostgreSQL |
| --- | --- | --- |
| Text | `CHAR`, `VARCHAR2`, `NCHAR`, `NVARCHAR2`, `CLOB`, `NCLOB` | `char`, `varchar`, `text` |
| Exact number | `NUMBER`, `INTEGER`, `FLOAT` | `smallint`, `integer`, `bigint`, `numeric` |
| Binary floating point | `BINARY_FLOAT`, `BINARY_DOUBLE` | `real`, `double precision` |
| Date and time | `DATE`, `TIMESTAMP` | `date`, `timestamp` |
| Date and time with time zone | `TIMESTAMP WITH [LOCAL] TIME ZONE` | `timestamptz` |
| Binary | `RAW`, `BLOB` | `bytea` |
| Boolean | `BOOLEAN` (23ai) | `boolean` |

Columns of the same family are compared and written directly, under the rules above. Columns of different families are converted automatically when the pair is in the table below. Synchronization goes one way, so a value is written in the **target's standard form**, and the conversion is accepted only if it **keeps the value**: nothing rounded, truncated or dropped. Two texts with the same value (`'1.20'` and `'1.2'`) become the same number; that is not a loss, since the target holds the value, not the notation. A value that cannot be converted without loss, or a text that is not a value of the target's family (`'abc'` into a number), fails the table, naming the table, the column and the row position, never the value.

| Source family | Target family | Conversion |
| --- | --- | --- |
| Boolean | Exact number | `true` → `1`, `false` → `0` |
| Exact number | Boolean | `1` → `true`, `0` → `false`; any other number fails |
| Exact number | Binary floating point | only if the double (or float) holds the number exactly (`0.5` yes, `0.1` no) |
| Binary floating point | Exact number | through its shortest decimal form (`0.1`), which must fit the target's precision and scale; `NaN` and the infinities fail |
| Exact number | Text | plain notation with the source column's declared scale (the value's own when none is declared), no exponent, no grouping: `12345`, `-1234.50` |
| Text | Exact number | a decimal numeral in ASCII digits: optional sign, digits with an optional `.` (`.5` and `5.` too), optional exponent (`+01`, `1.20`, `1e3`, `-0`); its value must fit the target's precision and scale (`1.20` into `numeric(10,1)` is `1.2`, `1.25` fails); blanks, grouping, locale separators, `NaN`, hexadecimal and anything else fail |
| Binary floating point | Text | shortest decimal form that reads back to the same value (`0.1`, `4.9E-324`, `NaN`, `Infinity`) |
| Text | Binary floating point | a decimal numeral as above, or exactly `NaN`, `Infinity`, `-Infinity`; the double (or float) must keep its value: its shortest decimal form has the text's value (`0.10` yes, `0.10000000000000001` no), and a value beyond its range fails |
| Date and time | Text | `yyyy-MM-dd` for a date, `yyyy-MM-dd HH:mm:ss` with a fraction without trailing zeros (`2026-11-27 13:45:00.123`) for a timestamp |
| Text | Date and time | `yyyy-MM-dd`, or `yyyy-MM-dd HH:mm:ss` with a blank or an ISO `T` and an optional fraction of one to nine digits; the value must fit the target (a time of day fails into a date, a fraction finer than it keeps fails); anything else fails |
| Date | Timestamp | at midnight |
| Timestamp | Date | only if the time of day is zero; Oracle `DATE` holds a time of day, so it is a timestamp to PostgreSQL `timestamp` and a date only to PostgreSQL `date` under this rule |

A text written into a text column is the source value in the target's standard form above, so a new or changed row gets `'1'` for the number `1`; a target text that already holds the value in another notation (`'01'`) is not a difference (see [Comparing values](#comparing-values)). Conversions never depend on the locale, the time zone or the session settings of either database or of the JVM (a time zone is used only when [declared](#declared-conversions)).

Not converted automatically, because they need information the columns do not carry, and failing validation: a timestamp with time zone and one without (which zone?), text that encodes a boolean (`'Y'`/`'N'`, `'S'`/`'N'`, `'T'`/`'F'`), binary and text (which encoding?), and LOBs and their non-LOB counterparts of another family. All but the LOBs can be [declared per column](#declared-conversions).

Engine-specific types (PostgreSQL `json`, `jsonb`, arrays, enums, `interval`, `inet`; Oracle `INTERVAL`, object types, `XMLTYPE`) are synchronized only between two databases of the same engine, in the engine's own text form.

Identity columns keep the source's values: `GENERATED BY DEFAULT` on both engines, and on PostgreSQL also `GENERATED ALWAYS`, inserted with `OVERRIDING SYSTEM VALUE` and left out of updates (a matched row whose value differs there fails the table, since no update can change it). An Oracle `GENERATED ALWAYS` identity cannot be written: such a target column fails validation unless it is excluded. Writing keys does not advance a target identity or sequence; resynchronize it in the post hook (see [Hook variables](#sql-hooks)).

#### Declared conversions

`conversions`, in a table of the tables file, gives the information a pair of columns does not carry. It is keyed by source column, and each column declares exactly one of:

```yaml
tables:
  - name: CUSTOMER
    conversions:
      CREATED_AT: {timeZone: America/Santiago}
      ACTIVE: {boolean: {true: 'Y', false: 'N'}}
      PHOTO_HASH: {encoding: hex}
```

| Declaration | Between | Conversion |
| --- | --- | --- |
| `timeZone` | a timestamp without time zone (or a date) and one with | the side without time zone holds local times of that zone: a region (`America/Santiago`) or a fixed offset (`'+00:00'`, `UTC`). A local time that the zone's clocks skip fails, and so does one that they repeat, in both directions, since it would not say which instant it was; infinite timestamps fail |
| `boolean` | a boolean and text | `true` and `false` are each written and read as the given text, compared exactly (case included; the blanks that pad a `CHAR` aside). Any other text fails, in the source; in a target text it is a difference. The texts must differ, be non-empty and not end in a blank; quote those that YAML would read as something else (`yes`, `1`) |
| `encoding` | binary and text | `hex` (two digits per byte; written in upper case, read in either), `base64` (RFC 4648 with padding, no line breaks) or `utf-8` (the binary side holds the UTF-8 bytes of the text). A text that is not in the encoding, or bytes that are not valid UTF-8, fail; so do bytes ending in a blank (`0x20`) into a `CHAR`, whose padding would hide it |

Each works in both directions, whichever side is the source, and `NULL` stays `NULL`. As with the automatic conversions, the result must fit the target ([Comparing values](#comparing-values)), failures name the table, the column and the row position, never the value, and a target text that already holds the value is not updated (`ab` holds the byte that would be written as `AB`). The zone rules are those of the Java runtime that runs ConciliumDb.

A declaration is rejected when the pair of types is not the one it converts, when a column is a LOB, a key, excluded, computed by the target or absent from the source.

## Applying changes

`cdb-sync` reads each side on its own connection. The source is read in a read-only transaction that gives every table of the transfer one consistent snapshot (Oracle `SET TRANSACTION READ ONLY`, PostgreSQL `REPEATABLE READ READ ONLY`); the target is read the same way on a reader connection, and changes are written on a separate writer connection, so commits never close the cursors being read. Oracle cannot read a table in a read-only transaction right after its definition changed (`ORA-01466`), for example by the pre hook; the transaction is then started again, before any row is read, for a few seconds.

- **Batches.** Inserts, updates and deletes are collected and sent as JDBC batches of 500 rows, and each batch is committed. No transaction spans a table, a transfer or the job; a large synchronization does not hold locks, Oracle undo or PostgreSQL's vacuum horizon until its end.
- **Order.** Inserts and updates are applied in table order. A table's deletes wait for the end of the transfer when the target database enforces a foreign key to it from a table of the same transfer (an enabled Oracle constraint, a PostgreSQL key whose trigger fires in the session; a key that deletes in cascade counts too, since the child row may still be updated), or from the table itself. They are kept as row locators with their key values and run in reverse table order, so children go before their parents; a table that references itself deletes in rounds, a row only once no other row references it. The keys are read after the pre hook, which may enable or disable them. The deletes of any other table run in batches of 500 as its rows are processed, together with its inserts and updates. Constraints declared `DEFERRABLE INITIALLY DEFERRED` are checked at each commit.
- **Concurrent changes.** ConciliumDb takes no locks. Every `UPDATE` and `DELETE` matches both the row locator and the key values read from the target (`IS NULL` for a null key value). A statement that affects no row means the target changed after it was read. It does not stop the run: it is written to standard error as soon as its batch reports it, naming the table and the position of the row in the target read (never its key), and the remaining rows, tables, hooks and transfers are processed; the run then exits with `1`, and running it again applies what still differs. The key check keeps a locator that was reused for a row with another key from changing that row. Writes by other sessions to rows outside the scope do not interfere, so no write-free window is needed when only ConciliumDb writes the rows inside the scope. When other sessions also write them, the run can fail, or overwrite or delete what they changed. SQL hooks that affect other sessions, such as disabling triggers or constraints, can require a window without writes.
- **Long reads.** The source and target snapshots last as long as the transfer. On Oracle a very long transfer can fail with `ORA-01555` when undo is too small; split the job into more transfers or narrow `where`.
- **Failures.** Any other failure rolls back only the batch in progress and stops the run; earlier batches, tables and transfers stay committed, and there is **no distributed transaction**. Re-running `cdb-sync` reads both sides again and applies only what still differs.

**A failed or interrupted run leaves the target partly synchronized**: only a successful run brings it to the source's state.

## SQL hooks

Hooks are plain SQL statements ending in `;` (a `;` inside a literal, identifier or comment of the target's dialect, such as PostgreSQL `E'...'` or Oracle `q'[...]'`, does not end one; a PostgreSQL dollar-quoted body holding `;` is refused), run on the target in autocommit, exactly as written, with no procedural blocks. They handle what ConciliumDb deliberately does not: disabling or re-enabling triggers, cleaning rows outside the scope, resynchronizing sequences and identities.

- **Conditional statements**: `-- cdb:run-if <query>` and `-- cdb:skip-if <query>` before a statement run it only if the query returns a row (or none). A `-- cdb:` comment that is not a valid directive fails the transfer before its pre hook runs.
- **Hook variables**: `-- cdb:set <query>` reads exactly one row and stores each column, under its label, as a variable of the transfer. A label starts with a letter or `_` and holds letters, digits and `_`; names are case-insensitive, and an undefined one fails. A variable is used in one of three ways:
  - `:name` is a bind variable, sent with its type; `NULL` is allowed.
  - `${name}` is replaced by an SQL literal of the target's dialect: exact numbers, text, dates, timestamps without time zone and, on PostgreSQL, booleans. `NULL` and other types fail.
  - `$${name}` is replaced by the text as is, once checked to be an identifier, optionally qualified by a schema. Inside a double-quoted identifier it is the only form replaced, and takes no schema.

  Nothing is replaced inside single-quoted literals, comments or PostgreSQL's `E'...'` and dollar-quoted strings. Variable values are never printed, and neither are the names a `cdb:set` query returns, since an alias can be built from a value: the log reports how many variables were set.

```sql
-- cdb:set SELECT max(customer_id) AS max_id FROM crm.customer
SELECT setval('crm.customer_customer_id_seq', ${max_id});
```

A hook failure names the hook and the position of the statement; neither the SQL nor variable values are printed.

Hooks must be idempotent or guarded, since re-running the command is the recovery strategy.

## Environment configuration

Environment configuration maps aliases to physical databases and is kept separate from the job:

```yaml
version: 1
environment: qa

databases:
  CRM:
    engine: postgresql
    jdbcUrl: "jdbc:postgresql://qa-crm:5432/crm"
    username: "sync_user"
  GL_COPY:
    engine: oracle
    jdbcUrl: "jdbc:oracle:thin:@//qa-gl:1521/GLQA"
    username: "SYNC_USER"
```

- **Names.** Aliases are upper case: letters `A-Z`, digits and `_`, starting with a letter. Environment names are lower case: letters `a-z` and digits, starting with a letter. Lookups are exact.
- **Passwords** are never written in this file: they come from a variable or from the local secrets file (see [Connections and secrets](#connections-and-secrets)). A `credential` field fails: the password is looked up by the alias.
- **`protected`** is optional, at the top of the environment file (see below). When present it must be `true` or `false`: `protected:` without a value, or `protected: null`, fails instead of reading as unprotected.
- **Environment variables.** Every setting of a connection can come from a variable named after the environment, in upper case, and the alias; a variable wins over the file:

  | Setting | Variable | For `CRM` in `qa` |
  |---|---|---|
  | `engine` | `CDB_<ENV>_<ALIAS>_ENGINE` | `CDB_QA_CRM_ENGINE` |
  | `jdbcUrl` | `CDB_<ENV>_<ALIAS>_URL` | `CDB_QA_CRM_URL` |
  | `username` | `CDB_<ENV>_<ALIAS>_USER` | `CDB_QA_CRM_USER` |
  | password | `CDB_<ENV>_<ALIAS>_PASSWORD` | `CDB_QA_CRM_PASSWORD` |

  Source and target are named the same way, each by its own environment, so one shell can hold both: with `--source-environment dev --environment qa`, the source `CRM` reads the `CDB_DEV_CRM_*` variables and the target `CRM` the `CDB_QA_CRM_*` ones.
- **`databases`** may be omitted, for an environment file that only declares `protected: true` and takes every database from variables.

### Protected environments

An environment file that declares `protected: true` (next to `environment:`) is never written by accident:

```yaml
version: 1
environment: prod
protected: true
```

- `cdb-sync` refuses to run, before reading any row, when a target alias resolves in a protected environment and `--confirm` does not name that environment exactly (`--confirm prod`). The confirmation names the environment, not a yes/no answer, so a command copied from another environment does not pass.
- `cdb-diff` never needs it, since it writes nothing; reading a protected environment as a source needs no confirmation either.
- `CDB_<ENV>_PROTECTED=true` (`CDB_PROD_PROTECTED` for `prod`) protects the environment as well, which covers an environment whose databases all come from environment variables and that has no file. The variable can only add protection: `false` does not lift `protected: true` from a file, and any value other than `true` or `false`, an empty one included, fails. A `CDB_PROTECTED` variable, without an environment name, also fails instead of being ignored.
- `limits:` next to `protected: true` sets the default [limits](#limits) of every table of the environment, with the same syntax; each kind a table does not declare takes the default, and a table's own value wins, `unlimited` included. `limits` without `protected: true` fails. The defaults are those of the target environment.
- **Automatic protection by database.** A target database is protected unless it proves otherwise: before writing, `cdb-sync` looks for a table `CDB_UNPROTECTED` in the schema of the user it connects as, with exactly one row whose `ENVIRONMENT` column holds the name given in `--environment`. Without it (or if the user cannot see or read it, if it holds several rows, or if it names another environment), the database is treated as protected: `--confirm <environment>` is required and the default limits below apply, even if the environment file does not say `protected: true`. With the marker, the configuration decides: `protected: true` or `CDB_<ENV>_PROTECTED` still protect, and the marker never removes them. The environment name inside the marker keeps a clone of another environment's database protected. ConciliumDb never creates or changes the marker: a DBA releases a database on purpose, for example:

  ```sql
  CREATE TABLE CDB_UNPROTECTED (ENVIRONMENT VARCHAR(100) NOT NULL);
  INSERT INTO CDB_UNPROTECTED VALUES ('qa');
  COMMIT;
  ```

  The check runs for every transfer before anything is written; `cdb-diff` does not need the marker.

  **PostgreSQL.** The marker is read from the schema named after the connected user, not from `public` and not through `search_path`. For a user `app`:

  ```sql
  CREATE SCHEMA IF NOT EXISTS app AUTHORIZATION app;
  CREATE TABLE app.CDB_UNPROTECTED (ENVIRONMENT VARCHAR(100) NOT NULL);
  INSERT INTO app.CDB_UNPROTECTED VALUES ('qa');
  GRANT SELECT ON app.CDB_UNPROTECTED TO app;
  ```

  Creating that schema can change where unqualified names resolve: under the default `search_path` (`"$user", public`) the new schema comes first, so a job that declares no `schema` would no longer find tables that live in `public`. If the user had no schema of its own, keep the previous resolution in the same operation, for example:

  ```sql
  ALTER ROLE app SET search_path TO public;
  ```

  This applies to sessions opened afterwards, and also affects other applications that connect as that user. Declaring `schema` in the tables file fixes the table lookup alone; unqualified names in hooks still follow `search_path`.
- **A protected environment or database always limits the changes**, even without `limits:` (also one protected only by `CDB_<ENV>_PROTECTED`, or by a missing marker): each kind that neither the table nor the environment declares is limited to 10% for deletes and 50% for inserts and updates. A first load into an empty target, or a table that legitimately changes more, needs `unlimited` for that kind, in the table or in the environment's `limits`. An environment that is not protected has no limit unless a table declares one.
- The recommended practice for protected targets is to run `cdb-diff` first and review its counts, then `cdb-sync` with `--confirm`, and to use an account that holds only the privileges of the job (`DELETE` only on tables with `delete: true`).

## Connections and secrets

Passwords are never stored in the job files and never appear in logs. The built-in password provider reads each one from `CDB_<ENV>_<ALIAS>_PASSWORD` (set but empty means an empty password), falling back to the entry of the alias in the encrypted local secrets file of the environment, `<config-dir>/<environment>.secrets.json`:

```json
{
  "CRM": "",
  "GL_COPY": ""
}
```

Other sources (a corporate vault, a scheduler's secret store) are added as password providers; see [`DEVELOPMENT.md`](DEVELOPMENT.md#password-providers).

### Initialization

`cdb-init` is **cumulative and never overwrites**. `--pair` is repeatable (at least one) and takes `SOURCE:TARGET`, or `ENGINE:SOURCE:ENGINE:TARGET` to set the engines of new environment entries (`oracle` or `postgresql`, default `oracle`). For each pair it ensures a transfer in `job.yml`, a `<SOURCE>.<TARGET>.tables.yml` template and empty hooks in the job directory, entries for the aliases in the source and target environment files, and empty secrets. Aliases are upper-cased and engines lower-cased. Source aliases go to the `--source-environment` file (default: `--environment`) and target aliases to the `--environment` file; the secrets file of each environment gets an empty entry per alias. When pairs give one alias of one environment its engine more than once, a given engine wins over an omitted one and two different engines fail. Nothing is written when any file cannot be read or extended or when two files would land on the same path (the job directory used as `--config-dir` with an environment named `job`), and the master key is created only after the files were written. Existing entries and files are never modified; YAML is rewritten with a YAML library, so comments of a rewritten file are not kept.

### Local secrets

`cdb-crypt` encrypts every non-empty cleartext value of `<config-dir>/<environment>.secrets.json` in place with AES-256-GCM (`enc:v1:aes256gcm:<nonce>:<ciphertext>`). The master key comes from `CDB_MASTER_KEY` or `~/.conciliumdb/cdb.key`, created with owner-only permissions. `cdb-diff` and `cdb-sync` encrypt cleartext values on the fly when the secrets file is the source of a password. Protection at rest on one machine, not a vault: anyone holding the key can decrypt.

## Runtime and database support

- **Implementation language:** Java 25 (LTS).
- **Database access:** plain JDBC; no DBUnit, since no dataset file is involved.
- **Configuration format:** YAML.
- **Initial engines:** Oracle and PostgreSQL, in the four combinations (Oracle → Oracle, PostgreSQL → PostgreSQL, Oracle → PostgreSQL, PostgreSQL → Oracle).
- **Distribution:** four Java CLI executables as a folder with launcher scripts.

Each engine is a profile behind the engine contract: key order (`ORDER BY` expression and comparator input), row locator, reading values into the canonical model, binding them for writing, what its columns can store, literals for hook variables. Adding an engine (SQL Server, MySQL/MariaDB) means implementing that contract and its cross-engine tests with every supported engine.

## Errors, repeatability and observability

- Commands execute sequentially and stop on failure, except for an update or delete that affects no row, which makes `cdb-sync` fail at its end (see [Applying changes](#applying-changes)).
- Successful execution returns exit code `0`; any failure returns `1`. `cdb-diff` returns `2` when it completes and finds differences.
- Logs identify the job, environments, transfer (with its position), table and error cause, without revealing credentials, JDBC URLs or row values. Database drivers quote row values in their messages, so a database error is reported as its kind, the constraint or column it names, and its codes. PostgreSQL's messages are never shown: an error of the statement itself is named by its code (syntax error, undefined column, undefined table, insufficient privilege and so on), and the server log holds the full message.
- Re-running `cdb-sync` starts from the first transfer and converges: rows already synchronized are compared and left alone.

## What ConciliumDb does not do

- **No schema management.** It does not create, alter or compare tables, indexes, constraints or other objects.
- **No value transformation, masking or anonymization.** Values are copied with the same meaning; only [exact type conversions](#type-conversions), automatic or [declared](#declared-conversions), are applied.
- **No locking.** Concurrent writers to the target tables are not coordinated.
- **No continuous replication, change capture or two-way synchronization.**
- **No automatic dependency discovery.** The job author orders the tables; constraints enforce integrity.
- **No parallelism or resume support.**
- **No distributed transactions.** Changes may be partially committed on failure.

## Planned and deferred

Decided against for now, to be revisited with a real case:

- **External sort** for text keys in databases whose binary order is not code point order. Such tables fail validation (DEC-025).
- **Checksum mode** for very large tables across a network (DEC-026).

## Security

ConciliumDb handles database credentials and real data. Report vulnerabilities privately as described in [`SECURITY.md`](SECURITY.md), not in public issues. Never publish secrets files or JDBC URLs with credentials.

## Contributing

Bug reports, fixes, tests and documentation are welcome; see [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`DEVELOPMENT.md`](DEVELOPMENT.md).

## License and governance

ConciliumDb is licensed under the [Apache License 2.0](LICENSE). See [`NOTICE`](NOTICE), [`LICENSE-DUAL.md`](LICENSE-DUAL.md) (open-source and optional commercial licensing), [`COMMERCIAL-EDITION-NOTICE.md`](COMMERCIAL-EDITION-NOTICE.md) and [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md). JDBC drivers are not redistributed; you supply them and their licenses apply.

### Governance and Ownership

- **Maintainer:** Inversiones Etimo SpA — contacto@etimo.cl — https://www.etimo.cl
- **Contributions:** see [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`DEVELOPMENT.md`](DEVELOPMENT.md). Issues and discussions are public; pull requests target `development`.
- **Release model:**
  - `development` is the integration branch for new work.
  - `main` holds stable releases only.
  - Tags (`vX.Y.Z`) and the changelog define official versions.

### Ownership

All intellectual property and trademarks for ConciliumDb are owned by **Inversiones Etimo SpA**. Open-source distribution under the Apache 2.0 license does **not** transfer ownership of the software or brand. Any proprietary extensions, hosted services, or commercial editions may be offered solely by Inversiones Etimo SpA.

## Project intent

ConciliumDb aims to **bring a set of tables in line with their source, across engines, with one command whose changes can be reviewed before they are applied** (`cdb-diff`) and that is safe to run again, without becoming a replication platform.
