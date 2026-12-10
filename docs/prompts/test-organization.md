# Test organization

One test class per functional contract from the spec, not per source class.
The governing `README.md` section decides the class. Complements
`test-authoring.md`.

| Level | Location | Scope |
|---|---|---|
| core | `src/test/java/cl/etimo/conciliumdb/*Test.java` | Engine-independent contract (merge, comparison, configuration) |
| adapter | `src/test/java/cl/etimo/conciliumdb/adapters/<engine>/` | Engine SQL, key order, locator; mocked connection |
| integration | `src/test/java/cl/etimo/conciliumdb/integration/<engine>/` | Real disposable DB; opt-in `@Tag("<engine>_integration")` |
| cross-engine | `src/test/java/cl/etimo/conciliumdb/integration/cross/` | Two real disposable DBs of different engines; opt-in `@Tag("cross_engine_integration")` |

Integration tests are excluded by default; run with `mvn test -Poracle-integration`,
`mvn test -Ppostgresql-integration` or `mvn test -Pcross-engine-integration`
(tags `oracle_integration`, `postgresql_integration`, `cross_engine_integration`).
Test resources go in `src/test/resources`.

Every behavior that depends on two engines (key order, value comparison, type
compatibility) is tested in both directions of each supported pair
(Oracle → PostgreSQL and PostgreSQL → Oracle) and within each engine.

Error paths live in the class of the contract that raises them.

Contract-to-class map (extend as contracts are defined):

| Contract | Class |
|---|---|
| README > Initialization (`cdb-init`) | `ProjectInitializationTest` |
| README > Local secrets (`cdb-crypt`) | `SecretEncryptionTest` |
| README > Job configuration, Environment configuration | `ConfigurationTest` |
| README > Connections and secrets (password provider, JDBC resolver) | `PasswordTest` |
| README > Commands (`--help`, `--version`, arguments) | `CommandLineTest` |
| README > Installation (launchers, `lib/`) | `DistributionIT` (Failsafe, runs after `package` in `mvn verify`) |
| README > How the merge works | `MergeTest` |
| README > Key order | `KeyOrderTest`; per engine `integration/<engine>/*KeyOrderTest`; `integration/cross/CrossKeyOrderTest` |
| README > Comparing values | `ValueComparisonTest`; `integration/cross/CrossValueRoundTripTest` |
| README > Type conversions | `TypeConversionTest` (each matrix pair both ways, inexact values fail); `integration/cross/CrossTypeConversionTest` |
| README > Protected environments | `ProtectedEnvironmentTest` (refusal before any read, exact `--confirm`, `CDB_<ENV>_PROTECTED`); `AutomaticProtectionTest` (unprotection marker); per engine `adapters/<engine>/*EngineTest` |
| README > `cdb-diff` exit codes | `DiffCommandTest` (`0` in sync, `2` differences, `1` failure) |
| README > Difference report | `DiffReportTest` |
| README > Applying changes (batches, deletes, order) | `ApplyTest`; per engine `integration/<engine>/*ApplyTest` |
| README > Hook variables | `HookVariablesTest`; per engine `integration/<engine>/*HookVariablesTest` |
| README > Tables file > Limits, Protected environments (default limits), Job configuration (`preflight`) | `LimitsTest` |
