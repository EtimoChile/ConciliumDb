# ConciliumDb — Development Guide

## Setup

Install JDK 25 and Maven 3.9 or newer, and make sure `JAVA_HOME` points to the
JDK (the compiler targets Java 25).

Install the Git hook so Spotless and the unit tests run on commits:

```bash
pre-commit install
```

## Daily workflow

Format and check formatting:

```bash
mvn spotless:apply
mvn spotless:check
```

Run the unit tests, or the whole build:

```bash
mvn test
mvn verify
```

The compiler runs with `-Xlint:all -Werror`. `mvn verify` also builds the folder
distribution and the `.zip` / `.tar.gz` archives under `target/` and runs
`DistributionIT` against the generated launchers.

Run all hooks without committing:

```bash
pre-commit run --all-files
```

Pull requests and pushes to `development` or `main` run `spotless:check` and
`mvn verify` in GitHub Actions (`quality`), which publishes a coverage summary
and the distribution archives. Pull requests (and manual runs) also run the
container tests: `postgresql-integration`, `oracle-integration` and
`cross-engine-integration`.

## Coverage

`mvn verify` writes the JaCoCo report of the unit tests to `target/site/jacoco/`.
In CI each container job adds its tests to the unit coverage and uploads the
combined report.

## Managing dependencies

Versions are properties in `pom.xml`. JDBC drivers are `provided`: they are on
the build and test classpath but never in the distribution (DEC-011). When a
dependency changes, update [`THIRD_PARTY_LICENSES.md`](THIRD_PARTY_LICENSES.md).

## Container integration tests

They are excluded from the default build and need Docker. Each starts a
disposable engine; never use a shared or production database. The cross-engine
profile starts one container per engine and synchronizes in both directions.

```bash
mvn test -Ppostgresql-integration
mvn test -Poracle-integration
mvn test -Pcross-engine-integration
```

The Oracle image is large and slow to start; allow several minutes.

## Code shared with InitiumDb

Secrets, password providers, configuration names, SQL hooks (directives and
variables) and SQL literals follow InitiumDb's specification and are ported
from its code base, renaming the prefixes (`idb` → `cdb`, `IDB_` → `CDB_`).
How passwords and environment variables are named differs (DEC-036).
The key order (`db/KeyOrder` in InitiumDb, DEC-027 there) is the starting point
of the merge comparator. Fixes found in either project should be considered for
the other by hand: the projects do not share a library (DEC-023).

## Password providers

`cdb-diff` and `cdb-sync` obtain each database password from a
`PasswordProvider` (`cl.etimo.conciliumdb.core`), asked for one alias of one
environment:

```java
public interface PasswordProvider {
  String password(String environment, String alias, String username);
}
```

The built-in `DefaultPasswordProvider` reads the `CDB_<ENV>_<ALIAS>_PASSWORD`
environment variable and falls back to the entry of the alias in the encrypted
local secrets file of the environment. A provider for another source (a
corporate vault, the secret store of a scheduler) implements the same
interface; where its secrets are filed by account or by path rather than by
alias, mapping the arguments to them is its job. It must:

- never log, print or include the password in an exception message;
- fail with a `ConciliumDbException` that names the environment, the alias and
  the source, so the command reports it and exits with code `1`;
- not cache passwords beyond the run of a command.

## Branches and releases

- `development` is the integration branch; work branches start from it and
  pull requests target it.
- `main` holds releases only and is protected. Every change follows the same
  path, release commits included: work branch, then `development`, then `main`.
- Releases are tagged `vX.Y.Z` on `main`; the tag triggers the release workflow
  (`.github/workflows/release.yml`).

On the `development` branch the version is `X.Y.Z-SNAPSHOT` (a build in
progress); a release has no suffix. To release:

1. On a branch `release/X.Y.Z` cut from `development`, rename the `Unreleased`
   heading of `CHANGELOG.md` to the version being released and the release date,
   set the version
   (`mvn versions:set -DnewVersion=X.Y.Z -DgenerateBackupPoms=false`) and commit
   (`git commit -am "Release X.Y.Z"`). Merge it into `development` with a pull
   request.
2. Open a pull request from `development` into `main` and merge it with a merge
   commit (not squash). Merge nothing else into `development` in between: it
   would become part of the release.
3. Tag the merge commit on `main` and push the tag:
   `git tag vX.Y.Z && git push origin vX.Y.Z`.
4. The release workflow checks that the tag equals the pom version, runs
   `mvn clean verify` and publishes the GitHub release with the archives and
   `SHA256SUMS`.
5. On a branch cut from `development`, merge `main`, move to the next snapshot
   and merge it into `development` with a pull request.
