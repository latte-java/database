# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

## Documentation

- `docs/design/` — all design documents and specs (filenames prefixed with `YYYY-MM-DD-` creation date)
- `docs/implementation/` — all implementation plans (filenames prefixed with `YYYY-MM-DD-` creation date)

## Build system

Built with **Latte** (`project.latte`), not Maven/Gradle. Targets are invoked via the `latte` CLI from the repo root:

- `latte clean` — clean build outputs
- `latte build` — compile + JAR (no tests)
- `latte test` — runs TestNG suite (depends on `build`)
- `latte int` — local integration publish (depends on `test`)
- `latte release` — full release (depends on `clean` + `test`)
- `latte idea` — regenerate the IntelliJ `.iml`
- `latte print-dependency-tree`

Requires **Java 25** on the PATH. The `latte` CLI will tell you if it isn't.

### Running a single test

Use the `--test` flag on the `test` target:

```
latte test --test=VersionTest
```

## What this library is

A zero-runtime-dependency (JDK-only) SQL migration runner. `Migrator` applies `<semver>.sql`
scripts in SemVer order from a directory or classpath location and records each applied
version in a version table (default `versions`, configurable): `version VARCHAR(255) PRIMARY
KEY`, `checksum CHAR(64)` (lowercase hex SHA-256 of the file's raw bytes), `installed_instant
BIGINT` (epoch millis UTC). The spec and implementation plan for it live under
`docs/superpowers/` (they predate the `docs/` layout above).

## Architecture

- **Public API** (`org.lattejava.database.migration`): `Migrator`, `Version`, `Migration`,
  `MigrationException`, `ChecksumException` — nothing else. Internals live in the
  `…migration.internal` subpackage and are not exported; the test module can only see the
  public API, which is why nearly all tests drive `Migrator` end-to-end.
- **Dialects** (internal): detected from `DatabaseMetaData.getDatabaseProductName()` —
  PostgreSQL, MySQL/MariaDB, and Generic (H2, HSQLDB, anything else). A dialect supplies the
  cross-JVM lock and the parser's capability flags.
- **Locking is acquired FIRST**, before the version table even exists: session advisory locks
  (`pg_advisory_lock` keyed on 8 bytes of SHA-256 of the table name; MySQL
  `GET_LOCK('<table>.migration', -1)`). Generic has no session lock — each migration's
  transaction re-checks under `SELECT … FOR UPDATE`, with the PK as the hard backstop. Locks
  release in `finally` on every exit path; don't reorder that cleanup casually.
- **`SQLScriptParser`** (internal): single-pass lexer that splits scripts into statements.
  Dialect flags gate PG dollar-quoting/`E''` strings/nested block comments and MySQL
  `DELIMITER` directives (handled client-side, never sent), backticks, `#` comments, and
  backslash escapes. Branch order in its main loop is load-bearing.
- **Failure semantics**: checksum verification collects ALL mismatches before throwing
  `ChecksumException`; a pending version below the highest applied one fails fast
  (out-of-order); each migration runs in its own transaction — on PostgreSQL a failed
  migration leaves no trace (transactional DDL), on MySQL DDL commits implicitly so partial
  schema can remain, but the version row is never written either way.
- SemVer is strict (semver.org 2.0.0); build metadata (`+…`) is rejected in file names.

## Integration test databases

Tests are integration-first by design: everything runs through `Migrator` against real
engines (`VersionTest` is the lone unit-test exception). H2 runs in-memory and always
executes. PostgreSQL/MySQL tests connect to localhost — natively or Docker (commands in the
README) — and throw TestNG `SkipException` when unreachable, so **check the `Skips` count in
the TestNG summary**: a nonzero skip count means a database wasn't reached, not that things
passed. Connection overrides: `MIGRATION_TEST_PG_URL/_USER/_PASSWORD` and the
`MIGRATION_TEST_MYSQL_*` equivalents. The concurrency tests deliberately sleep ~2s inside a
migration to force lock contention — those tests being slow is intentional.

## Git worktrees

Create all git worktrees inside the project directory under `.worktrees/` (e.g. `git worktree add .worktrees/<branch-name> <branch>`). Never create worktrees in the home directory or anywhere else outside the repo.

## Java module system

Both main and test source roots have a `module-info.java`. The test module is `org.lattejava.database.tests` and `opens` itself to `org.testng` for reflection. Tests use `import module java.base;` / `import module org.testng;` — JDK 25 module imports, not class imports. New code should follow the same style.

## Code conventions

Authoritative rules live in `.claude/rules/` (auto-loaded for `**/*.java`):

- `java-code-conventions.md` — acronyms stay uppercase (`JSONProcessor`, not `JsonProcessor`), alphabetization defaults, in-class member order, prefer module imports
- `java-error-messages.md` — wrap runtime values in `[brackets]` in exception messages, log lines, and `toString()` output (not single or double quotes)

Don't reintroduce title-cased acronyms or quoted error values — both are inconsistent with the existing code.
