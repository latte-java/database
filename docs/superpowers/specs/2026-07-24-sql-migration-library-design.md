# SQL Migration Library — Design

**Date:** 2026-07-24
**Module:** `org.lattejava.database` (latte-java `database` project)
**Status:** Draft for review

## Purpose

A zero-dependency Java library that applies SQL migration scripts to a database in SemVer
order, tracks applied versions in a database table, verifies checksums of previously applied
migrations, and safely coordinates concurrent JVMs via database locking.

## Decisions made during brainstorming

| Topic | Decision |
|---|---|
| Supported databases | PostgreSQL, MySQL/MariaDB, H2, plus a generic ANSI fallback for anything else JDBC |
| Script execution | Dialect-aware statement splitter; execute statement-by-statement |
| Dependencies | Zero runtime dependencies (JDK only); JDBC drivers are test-scope |
| Architecture | Small focused components behind a single public entry point |
| Out-of-order migrations | Fail fast with `MigrationException` |
| Testing | H2 in-memory; PostgreSQL and MySQL on localhost (native or Docker) |

## Public API

Everything lives in a new package `org.lattejava.database.migration`, exported from the
module. The main module adds `requires transitive java.sql` (a `Connection` appears in the
public API).

```java
Migrator m = new Migrator(connection, Path.of("db/migrations"));            // directory
Migrator m = new Migrator(connection, Path.of("db/migrations"), "schema_versions");
Migrator m = new Migrator(connection, "db/migrations");                     // classpath location
Migrator m = new Migrator(connection, "db/migrations", "schema_versions");

List<Version> applied = m.migrate();  // throws MigrationException (ChecksumException is a subclass)
```

Public types:

- **`Migrator`** — the single entry point. Constructed with a `Connection`, a location
  (`Path` for a directory, `String` for a classpath location), and an optional version-table
  name. The table name defaults to `versions`; when a name is passed, that name is used both
  for reads and for table creation. (This is the intended reading of "creates it using the
  name `versions`" — `versions` is the default, not a hardcoded creation name.)
- **`Version`** — a record implementing strict SemVer 2.0.0: `major`, `minor`, `patch`,
  optional pre-release identifiers. Implements `Comparable` with semver.org precedence rules
  (numeric identifiers compare numerically, alphanumeric lexically, pre-release sorts before
  the release). Build metadata (`+build`) is **rejected** in migration file names because two
  files could then tie in precedence while being distinct files.
- **`Migration`** — a record: `Version version`, `String contents` (UTF-8), `String checksum`
  (lowercase hex SHA-256 of the file's raw bytes).
- **`MigrationException extends Exception`** — checked; thrown for version-table creation
  failure, invalid migration file names, duplicate versions, out-of-order migrations, lock
  failures, and SQL failures while applying a migration (cause is the `SQLException`; message
  includes the version and the failing statement's index and first line).
- **`ChecksumException extends MigrationException`** — checked; thrown when a recorded
  version's checksum does not match the corresponding file, or when no file exists for a
  recorded version. Collects **all** mismatches before throwing and reports them together.

Connection ownership: the caller owns the `Connection`. The library never closes it, and it
restores the connection's original `autoCommit` state before returning or throwing.

## The versions table

```sql
CREATE TABLE versions (
  version           VARCHAR(255) NOT NULL PRIMARY KEY,
  checksum          CHAR(64)     NOT NULL,
  installed_instant BIGINT       NOT NULL
)
```

- `version` — the exact base file name of the migration (e.g. `1.36.3`). The primary key
  doubles as a hard backstop against double-application: even if locking were defeated, two
  JVMs cannot both record the same version.
- `checksum` — lowercase hex SHA-256 of the migration file's bytes at the time it ran.
- `installed_instant` — when the migration completed, as epoch milliseconds UTC
  (`Instant.now().toEpochMilli()`, written via `setLong`). BIGINT over TIMESTAMP keeps the
  DDL and semantics identical across all dialects — no timezone conversion, no MySQL
  TIMESTAMP/DATETIME split, no JDBC 4.2 driver-support concerns in the generic fallback.

Existence is checked via `DatabaseMetaData.getTables` (checking as-given, upper-, and
lower-case forms to survive identifier-folding differences). If absent, the table is created
with the configured name. First-run race: on PostgreSQL/MySQL the advisory lock is already
held when this runs (it does not depend on the table existing), so creation is serialized;
on H2/Generic, if `CREATE TABLE` fails, existence is re-checked — another JVM may have won
the race; if the table now exists, proceed, otherwise throw `MigrationException`.

## Migration files

- A migration is a file named `<semver>.sql` (e.g. `1.36.3.sql`, `2.0.0-beta.1.sql`).
- Directory source: all `*.sql` files directly in the directory (no recursion). Non-`.sql`
  files are ignored. A `.sql` file whose base name is not valid SemVer → `MigrationException`
  (a misnamed migration silently skipped is worse than a hard failure).
- Classpath source: the location is resolved via `ClassLoader.getResources` (context class
  loader, falling back to the library's own). Both `file:` URLs (exploded classpath
  directories) and `jar:` URLs (entries listed via `JarFile`) are supported. Note: resources
  inside named JPMS modules are subject to resource encapsulation; users of modular jars must
  open the resource package or use the directory form.
- Contents are read as UTF-8. The checksum is computed over the **raw bytes** — reformatting,
  re-encoding, or changing line endings of an applied migration changes its checksum and will
  fail verification. This is deliberate.
- Two files whose versions compare equal in SemVer precedence → `MigrationException`.

## Dialects

Dialect is detected from `DatabaseMetaData.getDatabaseProductName()` and is an internal
(package-private) abstraction — not a public SPI. Four implementations:

| Dialect | Products | Locking | Splitter extras |
|---|---|---|---|
| PostgreSQL | PostgreSQL | Session advisory lock: `pg_advisory_lock(key)` where `key` is the first 8 bytes of SHA-256 of the qualified table name | Dollar-quoting `$tag$…$tag$`, `E'…'` backslash escapes, nested block comments |
| MySQL | MySQL, MariaDB | Session advisory lock: `GET_LOCK('<table>.migration', -1)` (infinite wait) | Backtick identifiers, backslash escapes in strings, `#` line comments, `DELIMITER` directives |
| H2 | H2 | `SELECT * FROM <table> FOR UPDATE` inside each migration's transaction, plus the PK backstop | Standard rules only |
| Generic | everything else (incl. HSQLDB) | Same as H2 | Standard rules only |

Why advisory locks instead of literally locking the table on PostgreSQL/MySQL: each migration
commits its own transaction, and a `LOCK TABLE` is released at commit — the lock would drop
between migrations, letting another JVM interleave. Session-scoped advisory locks are held
across commits, are automatically released if the JVM crashes (connection death), and are the
standard tool for exactly this job. The *intent* of "lock the versions table" — mutual
exclusion of concurrent migrators — is preserved; the doc flags this as a deliberate deviation
from the literal wording. Advisory locks are acquired with an infinite wait: the other JVM
holding the lock is running our migrations, and waiting for it is exactly what we want.

On H2/Generic there is no session-scoped lock, so each migration's transaction starts with
`SELECT … FOR UPDATE` on the versions table and re-checks that the migration is still
unapplied. On a completely empty table this cannot serialize two racers perfectly; the PK
constraint is the final guard (the loser's insert fails and it rolls back / reports). This
best-effort window is documented as a limitation; H2's typical role (tests, single-node dev)
makes it acceptable.

## SQL script parsing

`SQLScriptParser` is an internal (package-private) single-pass lexer, parameterized by
dialect capabilities. It is exercised through the `Migrator` API by the integration-test
scripts rather than unit-tested directly, so it needs no public surface:

- Understood everywhere: `--` line comments, `/* … */` block comments, `'…'` strings with
  `''` escaping, `"…"` quoted identifiers, `;` statement terminator at top level.
- PostgreSQL adds: dollar-quoting with optional tags (`$$…$$`, `$body$…$body$`), `E'…'`
  strings with backslash escapes, nested block comments.
- MySQL adds: `` `…` `` identifiers, backslash escapes inside strings, `#` line comments, and
  client-side `DELIMITER <token>` directives — a `DELIMITER` line changes the active statement
  terminator and is not sent to the server, exactly like the `mysql` CLI. This is how stored
  procedure bodies containing `;` are handled.
- Comments and whitespace-only fragments are not sent; statement text otherwise keeps its
  original formatting (newlines intact) so server-side error positions stay meaningful.
- Each produced statement carries its index and source line number for error reporting.

## The migrate() algorithm

1. Detect dialect; acquire the dialect lock **up front**. Advisory locks (PG/MySQL) exist
   independently of any table, so the entire run — including first-run table creation —
   happens under mutual exclusion, and no re-check after locking is ever needed. H2/Generic
   has no session-scoped lock to take here; its protection is per-migration (see Dialects).
2. Verify/create the versions table (see above).
3. Load all rows from the versions table; parse each `version` as SemVer (a row whose
   version does not parse — e.g. hand-edited — is a `MigrationException`); sort by precedence.
4. Load all migrations from the source; sort by precedence.
5. **Verify checksums**: for every table row, find the migration with the same version string.
   Missing file or different checksum → collect; if any collected → `ChecksumException`.
6. Compute pending = migrations whose version is not in the table. Any pending version with
   precedence **lower** than the highest applied version → `MigrationException`
   (out-of-order).
7. For each pending migration in SemVer order:
   1. Begin a transaction (`autoCommit = false`).
   2. H2/Generic only: `SELECT … FOR UPDATE` on the versions table; skip if this version
      appeared.
   3. Split the script; execute each statement with `Statement.execute()`.
   4. Insert the row (`version`, `checksum`, now) into the versions table.
   5. Commit.
   6. On any `SQLException`: roll back and throw `MigrationException` naming the version
      and statement. On PostgreSQL the failed
      migration leaves no trace (transactional DDL). On MySQL/MariaDB, DDL statements
      implicitly commit, so a failed migration can leave partial schema changes — documented
      loudly; the version row is not written either way, so a fixed script re-runs from the
      failed migration.
8. Release the lock and restore `autoCommit` in a `finally` — every exit path (success,
   nothing pending, `ChecksumException`, `MigrationException`) unlocks. Return the list of
   applied versions (empty when nothing was pending).

## Testing

Test-scope dependencies added to `project.latte`: `org.postgresql:postgresql`,
`com.mysql:mysql-connector-j`, `com.h2database:h2` (versions chosen at implementation time).
The existing `Placeholder`/`PlaceholderTest` files are deleted.

With one exception, all tests are integration tests driven through the `Migrator` public
API. The exception is a single unit-test class for `Version` (already public) that pins
SemVer 2.0.0 compliance directly: parsing of valid/invalid versions, the semver.org
precedence fixtures (numeric vs. alphanumeric identifiers, `1.2.0 < 1.10.0`, pre-release
before release, `1.0.0-alpha < 1.0.0-alpha.1 < 1.0.0-beta.2 < 1.0.0`), and rejection of
build metadata. Everything else is integration-tested: the splitter's correctness criterion
is "the real engine accepted
exactly what we sent," which asserting on split output in a unit test can only assume; the
same goes for SemVer ordering (observed through application order and the versions table)
and source loading. H2 scenarios always run; PostgreSQL and MySQL scenarios connect to
localhost (native or Docker) and throw TestNG `SkipException` with a clear message when the
database is unreachable.

The fixture migration scripts per dialect deliberately pack in the hard parsing cases:

- Line comments (`--` everywhere, `#` on MySQL) and block comments — including nested block
  comments on PostgreSQL, and comments containing semicolons and quotes.
- Multiline string literals; `''` doubling; backslash escapes (MySQL strings, PG `E'…'`).
- Quoted identifiers (`"…"`, backticks on MySQL) containing semicolons.
- Stored procedures/functions with semicolons in their bodies: `$$`-quoted on PostgreSQL,
  `DELIMITER`-wrapped on MySQL — then *called* by a later statement so the test proves the
  body reached the server intact.
- Statements with and without trailing `;`, blank fragments, odd whitespace.

Scenarios, run against each available database:

- Fresh database: version table created, all migrations applied in SemVer order (order
  observed via data effects, e.g. rows appended by each script), checksums recorded.
- Second run is a no-op; custom table name works.
- Checksums: file modified after being applied → `ChecksumException` reporting **all**
  mismatches; file deleted after being applied → `ChecksumException`.
- Failure modes: invalid file name, build metadata in a file name, two files with equal
  precedence, out-of-order version, unparseable version row in the table →
  `MigrationException`; failing statement mid-script → `MigrationException` with no version
  row recorded (and on PostgreSQL, no schema trace at all).
- Source loading: from a directory and from the classpath (exploded directory and jar).
- Concurrency (PostgreSQL/MySQL): two threads with separate connections race `migrate()` —
  every migration applies exactly once; the second connection blocks until the first
  finishes.

Connection details for local databases come from environment variables with sensible defaults
(e.g. `MIGRATION_TEST_PG_URL`, defaulting to `jdbc:postgresql://localhost:5432/...`); exact
names settled in the implementation plan.

## Out of scope (deliberately)

- Undo/rollback migrations, repeatable migrations, placeholders/templating, callbacks,
  multiple schemas, baseline-ing an existing database, configurable lock timeouts, and a CLI.
  All are YAGNI for the first version and can be added later without breaking the API.
