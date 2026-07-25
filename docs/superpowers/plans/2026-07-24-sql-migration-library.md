# SQL Migration Library Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** A zero-dependency Java library (`Migrator`) that applies SQL migration scripts in SemVer order, tracks them in a `versions` table with SHA-256 checksums, and coordinates concurrent JVMs with database locks.

**Architecture:** A single public entry point (`Migrator`) orchestrates small package-private components: two `MigrationSource` implementations (directory, classpath), a `Dialect` abstraction (PostgreSQL / MySQL / Generic, detected from `DatabaseMetaData`), and a `SQLScriptParser` statement splitter. Public surface: `Migrator`, `Version`, `Migration`, `MigrationException`, `ChecksumException`.

**Tech Stack:** Java 25, JPMS, latte-java build (`latte build`, `latte test`), TestNG. Test-scope JDBC drivers: H2, PostgreSQL, MySQL.

**Spec:** `docs/superpowers/specs/2026-07-24-sql-migration-library-design.md` — read it before starting any task.

## Global Constraints

- Java 25; JPMS modules `org.lattejava.database` (main) and `org.lattejava.database.tests` (test).
- Zero runtime dependencies. JDK only. JDBC drivers are test-scope only.
- All production code in package `org.lattejava.database.migration` under `src/main/java`.
- Acronyms stay fully uppercase in type names: `SQLScriptParser`, `SQLStatement` — never `SqlScriptParser`.
- Default version table name: `versions`. Schema: `version VARCHAR(255) NOT NULL PRIMARY KEY, checksum CHAR(64) NOT NULL, installed_instant BIGINT NOT NULL` (epoch millis UTC).
- Strict SemVer 2.0.0; build metadata (`+…`) rejected in migration file names.
- Testing is integration-first through `Migrator` (H2 always; PostgreSQL/MySQL on localhost with `SkipException` when unreachable). The single unit-test exception: `VersionTest`.
- Build/test commands: `latte build`, `latte test`. Run from the repo root. Java 25 is selected by `.javaversion` (already present, not committed).
- Commit after every task. The repo has the initial scaffolding **staged but uncommitted** — Task 1 commits it together with its own changes.

### Local databases for integration tests

| Env var | Default |
|---|---|
| `MIGRATION_TEST_PG_URL` | `jdbc:postgresql://localhost:5432/migration_test` |
| `MIGRATION_TEST_PG_USER` | `postgres` |
| `MIGRATION_TEST_PG_PASSWORD` | `postgres` |
| `MIGRATION_TEST_MYSQL_URL` | `jdbc:mysql://localhost:3306/migration_test` |
| `MIGRATION_TEST_MYSQL_USER` | `root` |
| `MIGRATION_TEST_MYSQL_PASSWORD` | `mysql` |

Docker one-liners (used by the human or CI, not by the build):

```bash
docker run -d --name migration-test-pg -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=migration_test -p 5432:5432 postgres:17
docker run -d --name migration-test-mysql -e MYSQL_ROOT_PASSWORD=mysql -e MYSQL_DATABASE=migration_test -p 3306:3306 mysql:9
```

PostgreSQL/MySQL tests must throw TestNG `SkipException` when the database is unreachable — never fail.

---

### Task 1: Scaffolding — modules, dependencies, cleanup

**Files:**
- Delete: `src/main/java/org/lattejava/database/Placeholder.java`
- Delete: `src/test/java/org/lattejava/database/tests/PlaceholderTest.java`
- Modify: `src/main/java/module-info.java`
- Modify: `src/test/java/module-info.java`
- Modify: `project.latte` (test dependencies)
- Modify: `.gitignore`

**Interfaces:**
- Consumes: nothing.
- Produces: a compiling skeleton — module `org.lattejava.database` exporting `org.lattejava.database.migration`, test module able to see TestNG + JDBC drivers.

- [ ] **Step 1: Delete the placeholder classes**

```bash
rm src/main/java/org/lattejava/database/Placeholder.java
rm src/test/java/org/lattejava/database/tests/PlaceholderTest.java
```

- [ ] **Step 2: Rewrite the main module descriptor**

`src/main/java/module-info.java` — the old `org.lattejava.database` package is now empty, so its export must go (exporting an empty package is a compile error):

```java
module org.lattejava.database {
  requires transitive java.sql;

  exports org.lattejava.database.migration;
}
```

This will not compile until the package exists — create it with a placeholder-free seed by adding the package directory now; the actual classes arrive in Task 2. To keep the build green in this task, create `src/main/java/org/lattejava/database/migration/package-info.java`:

```java
/**
 * SQL migration execution: {@link org.lattejava.database.migration.Migrator} applies
 * {@code <semver>.sql} scripts in order and records them in a version table.
 */
package org.lattejava.database.migration;
```

- [ ] **Step 3: Rewrite the test module descriptor**

`src/test/java/module-info.java`:

```java
module org.lattejava.database.tests {
  requires java.sql;
  requires org.lattejava.database;
  requires org.testng;
  requires com.h2database;
  requires org.postgresql.jdbc;
  requires com.mysql.cj;

  opens org.lattejava.database.tests to org.testng;
}
```

Contingency: if `latte build` fails with "module not found" for the three driver modules, latte puts test dependencies on the classpath instead of the module path — delete those three `requires` lines (DriverManager will service-load the drivers from the classpath).

- [ ] **Step 4: Add test-scope driver dependencies to `project.latte`**

Change the `test-compile` group to:

```
    group(name: "test-compile", export: false) {
      dependency(id: "org.testng:testng:7.10.2")
      dependency(id: "com.h2database:h2:2.3.232")
      dependency(id: "org.postgresql:postgresql:42.7.7")
      dependency(id: "com.mysql:mysql-connector-j:9.3.0")
    }
```

If a version fails to resolve, use the latest stable version of that artifact.

- [ ] **Step 5: Ignore the machine-local Java version file**

Append to `.gitignore` (the build's Java version is authoritative in `project.latte`; `.javaversion` is javaenv's per-machine selector):

```
.javaversion
```

- [ ] **Step 6: Verify the build**

Run: `latte build`
Expected: BUILD SUCCESSFUL (no tests exist yet; `latte test` would also pass with 0 tests).

- [ ] **Step 7: Commit (includes the previously staged initial scaffolding)**

```bash
git add -A
git commit -m "Project scaffolding: migration module layout, test-scope JDBC drivers"
```

---

### Task 2: Version — strict SemVer record (TDD)

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/Version.java`
- Test: `src/test/java/org/lattejava/database/tests/VersionTest.java`

**Interfaces:**
- Consumes: nothing.
- Produces: `public record Version(int major, int minor, int patch, String preRelease) implements Comparable<Version>` with `public static Version parse(String value)` (throws `IllegalArgumentException` on invalid input, including build metadata) and canonical `toString()` (`1.2.3` / `1.2.3-beta.1`). `preRelease` is `null` when absent.

- [ ] **Step 1: Write the failing test**

`src/test/java/org/lattejava/database/tests/VersionTest.java`:

```java
package org.lattejava.database.tests;

import java.util.ArrayList;
import java.util.List;

import org.lattejava.database.migration.Version;
import org.testng.annotations.DataProvider;
import org.testng.annotations.Test;

import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertNull;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;

public class VersionTest {
  @Test
  public void parse_valid() {
    assertEquals(Version.parse("1.36.3"), new Version(1, 36, 3, null));
    assertEquals(Version.parse("0.0.0"), new Version(0, 0, 0, null));
    assertEquals(Version.parse("2.0.0-beta.1"), new Version(2, 0, 0, "beta.1"));
    assertEquals(Version.parse("1.0.0-alpha-2.x.7"), new Version(1, 0, 0, "alpha-2.x.7"));
    assertNull(Version.parse("3.2.1").preRelease());
  }

  @DataProvider
  public Object[][] invalid() {
    return new Object[][]{
        {"1.0"}, {"1"}, {"01.0.0"}, {"1.00.0"}, {"1.0.0."}, {"a.b.c"}, {"1.0.0-"},
        {"1.0.0-01"},          // numeric pre-release identifier with leading zero
        {"1.0.0-beta..1"},     // empty identifier
        {"1.0.0+build"},       // build metadata is rejected by design
        {"1.0.0-rc.1+build"},  // build metadata is rejected by design
        {" 1.0.0"}, {"1.0.0 "}, {""}, {"v1.0.0"},
    };
  }

  @Test(dataProvider = "invalid")
  public void parse_invalid(String value) {
    assertThrows(IllegalArgumentException.class, () -> Version.parse(value));
  }

  @Test
  public void precedence_semverOrgChain() {
    // The exact chain from semver.org section 11, plus numeric-vs-numeric ordering
    List<String> expected = List.of(
        "1.0.0-alpha", "1.0.0-alpha.1", "1.0.0-alpha.beta", "1.0.0-beta",
        "1.0.0-beta.2", "1.0.0-beta.11", "1.0.0-rc.1", "1.0.0",
        "1.2.0", "1.10.0", "2.0.0");
    List<Version> shuffled = new ArrayList<>(List.of(
        Version.parse("1.10.0"), Version.parse("1.0.0-beta.11"), Version.parse("2.0.0"),
        Version.parse("1.0.0-alpha.1"), Version.parse("1.0.0"), Version.parse("1.0.0-rc.1"),
        Version.parse("1.0.0-alpha.beta"), Version.parse("1.0.0-beta.2"), Version.parse("1.2.0"),
        Version.parse("1.0.0-beta"), Version.parse("1.0.0-alpha")));
    List<Version> sorted = shuffled.stream().sorted().toList();
    assertEquals(sorted.stream().map(Version::toString).toList(), expected);
  }

  @Test
  public void precedence_details() {
    assertTrue(Version.parse("1.0.0-1").compareTo(Version.parse("1.0.0-2")) < 0);      // numeric vs numeric
    assertTrue(Version.parse("1.0.0-2").compareTo(Version.parse("1.0.0-10")) < 0);     // numeric, not lexical
    assertTrue(Version.parse("1.0.0-9").compareTo(Version.parse("1.0.0-a")) < 0);      // numeric < alphanumeric
    assertTrue(Version.parse("1.0.0-alpha").compareTo(Version.parse("1.0.0-alpha.1")) < 0); // prefix < longer
    assertEquals(Version.parse("1.0.0-beta.1").compareTo(Version.parse("1.0.0-beta.1")), 0);
  }

  @Test
  public void toString_roundTrips() {
    assertEquals(Version.parse("1.36.3").toString(), "1.36.3");
    assertEquals(Version.parse("2.0.0-beta.1").toString(), "2.0.0-beta.1");
  }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `latte test`
Expected: compile failure — `Version` does not exist.

- [ ] **Step 3: Implement Version**

`src/main/java/org/lattejava/database/migration/Version.java`:

```java
package org.lattejava.database.migration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A strict SemVer 2.0.0 version. Build metadata ({@code +…}) is rejected because two
 * migration files could otherwise tie in precedence while being distinct files.
 *
 * @param major      the major version
 * @param minor      the minor version
 * @param patch      the patch version
 * @param preRelease the dot-separated pre-release identifiers, or null when absent
 */
public record Version(int major, int minor, int patch, String preRelease) implements Comparable<Version> {
  // The official semver.org regex, group 5 (build metadata) matched only to reject it
  private static final Pattern PATTERN = Pattern.compile(
      "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
      + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
      + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$");

  /**
   * Parses a strict SemVer string such as {@code 1.36.3} or {@code 2.0.0-beta.1}.
   *
   * @param value the version string
   * @return the parsed version
   * @throws IllegalArgumentException if the value is not valid SemVer or contains build metadata
   */
  public static Version parse(String value) {
    if (value == null) {
      throw new IllegalArgumentException("Version must not be null");
    }

    Matcher matcher = PATTERN.matcher(value);
    if (!matcher.matches()) {
      throw new IllegalArgumentException("Invalid SemVer version [" + value + "]");
    }
    if (matcher.group(5) != null) {
      throw new IllegalArgumentException("Build metadata is not allowed in migration versions [" + value + "]");
    }

    return new Version(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
        Integer.parseInt(matcher.group(3)), matcher.group(4));
  }

  @Override
  public int compareTo(Version other) {
    int result = Integer.compare(major, other.major);
    if (result != 0) {
      return result;
    }
    result = Integer.compare(minor, other.minor);
    if (result != 0) {
      return result;
    }
    result = Integer.compare(patch, other.patch);
    if (result != 0) {
      return result;
    }

    // A pre-release version has lower precedence than the associated normal version
    if (preRelease == null) {
      return other.preRelease == null ? 0 : 1;
    }
    if (other.preRelease == null) {
      return -1;
    }

    String[] mine = preRelease.split("\\.");
    String[] theirs = other.preRelease.split("\\.");
    for (int i = 0; i < Math.min(mine.length, theirs.length); i++) {
      result = compareIdentifiers(mine[i], theirs[i]);
      if (result != 0) {
        return result;
      }
    }
    return Integer.compare(mine.length, theirs.length);
  }

  @Override
  public String toString() {
    return major + "." + minor + "." + patch + (preRelease == null ? "" : "-" + preRelease);
  }

  private static int compareIdentifiers(String a, String b) {
    boolean aNumeric = a.chars().allMatch(Character::isDigit);
    boolean bNumeric = b.chars().allMatch(Character::isDigit);
    if (aNumeric && bNumeric) {
      // No leading zeros (enforced by the pattern), so longer means larger
      int result = Integer.compare(a.length(), b.length());
      return result != 0 ? result : a.compareTo(b);
    }
    if (aNumeric != bNumeric) {
      return aNumeric ? -1 : 1; // numeric identifiers sort below alphanumeric ones
    }
    return a.compareTo(b); // ASCII sort order
  }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `latte test`
Expected: PASS — all VersionTest methods green.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "Add Version: strict SemVer 2.0.0 record with precedence ordering"
```

---

### Task 3: Exceptions, Migration record, directory source

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/MigrationException.java`
- Create: `src/main/java/org/lattejava/database/migration/ChecksumException.java`
- Create: `src/main/java/org/lattejava/database/migration/Migration.java`
- Create: `src/main/java/org/lattejava/database/migration/MigrationSource.java`
- Create: `src/main/java/org/lattejava/database/migration/DirectoryMigrationSource.java`

**Interfaces:**
- Consumes: `Version.parse(String)` (Task 2).
- Produces:
  - `public class MigrationException extends Exception` — constructors `(String)` and `(String, Throwable)`.
  - `public class ChecksumException extends MigrationException` — constructor `(String)`.
  - `public record Migration(Version version, String contents, String checksum)` — checksum is lowercase hex SHA-256 of the file's raw bytes; contents is the file decoded as UTF-8.
  - `interface MigrationSource` (package-private) — `List<Migration> load() throws MigrationException`, plus static helpers `toMigration(String fileName, byte[] bytes)` and `loadDirectory(Path directory, List<Migration> into)` reused by both sources.
  - `final class DirectoryMigrationSource implements MigrationSource` (package-private) — constructor `(Path directory)`.

These are package-private internals plus tiny public types; behavior is verified by the integration tests in Tasks 7–9. This task gates on compilation.

- [ ] **Step 1: Create the exceptions**

`src/main/java/org/lattejava/database/migration/MigrationException.java`:

```java
package org.lattejava.database.migration;

/**
 * Thrown when a migration run fails: the version table cannot be created, a migration file is
 * misnamed, versions are duplicated or out of order, a lock cannot be acquired, or a SQL
 * statement fails while a migration is being applied.
 */
public class MigrationException extends Exception {
  public MigrationException(String message) {
    super(message);
  }

  public MigrationException(String message, Throwable cause) {
    super(message, cause);
  }
}
```

`src/main/java/org/lattejava/database/migration/ChecksumException.java`:

```java
package org.lattejava.database.migration;

/**
 * Thrown when a previously applied migration no longer matches the recorded SHA-256 checksum,
 * or when the file for a recorded version no longer exists. The message lists every mismatch.
 */
public class ChecksumException extends MigrationException {
  public ChecksumException(String message) {
    super(message);
  }
}
```

- [ ] **Step 2: Create the Migration record**

`src/main/java/org/lattejava/database/migration/Migration.java`:

```java
package org.lattejava.database.migration;

/**
 * A single migration script.
 *
 * @param version  the version parsed from the file name (e.g. {@code 1.36.3.sql})
 * @param contents the script decoded as UTF-8
 * @param checksum lowercase hex SHA-256 of the file's raw bytes
 */
public record Migration(Version version, String contents, String checksum) {
}
```

- [ ] **Step 3: Create the source interface with shared loading helpers**

`src/main/java/org/lattejava/database/migration/MigrationSource.java`:

```java
package org.lattejava.database.migration;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import org.lattejava.database.migration.internal.*;

interface MigrationSource {
  List<Migration> load() throws MigrationException;

  static Migration toMigration(String fileName, byte[] bytes) throws MigrationException {
    String base = fileName.substring(0, fileName.length() - ".sql".length());
    Version version;
    try {
      version = Version.parse(base);
    } catch (IllegalArgumentException e) {
      throw new MigrationException(
          "Migration file [" + fileName + "] is not named <semver>.sql: " + e.getMessage(), e);
    }
    return new Migration(version, new String(bytes, StandardCharsets.UTF_8), sha256Hex(bytes));
  }

  static void loadDirectory(Path directory, List<Migration> into) throws MigrationException {
    if (!Files.isDirectory(directory)) {
      throw new MigrationException("Migration directory [" + directory + "] does not exist");
    }

    try (Stream<Path> files = Files.list(directory)) {
      for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
        String name = path.getFileName().toString();
        if (name.endsWith(".sql")) {
          into.add(toMigration(name, Files.readAllBytes(path)));
        }
      }
    } catch (IOException e) {
      throw new MigrationException("Unable to read migrations from [" + directory + "]", e);
    }
  }

  static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a mandatory JDK algorithm", e);
    }
  }
}
```

- [ ] **Step 4: Create the directory source**

`src/main/java/org/lattejava/database/migration/DirectoryMigrationSource.java`:

```java
package org.lattejava.database.migration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import org.lattejava.database.migration.internal.*;

final class DirectoryMigrationSource implements MigrationSource {
  private final Path directory;

  DirectoryMigrationSource(Path directory) {
    this.directory = directory;
  }

  @Override
  public List<Migration> load() throws MigrationException {
    List<Migration> migrations = new ArrayList<>();
    MigrationSource.loadDirectory(directory, migrations);
    return migrations;
  }
}
```

- [ ] **Step 5: Verify the build**

Run: `latte build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "Add exceptions, Migration record, and directory migration source"
```

---

### Task 4: Classpath migration source

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/ClasspathMigrationSource.java`

**Interfaces:**
- Consumes: `MigrationSource.toMigration`, `MigrationSource.loadDirectory` (Task 3).
- Produces: `final class ClasspathMigrationSource implements MigrationSource` (package-private) — constructor `(String location)`. Resolves via the context class loader (falling back to the library's own), handles `file:` and `jar:` URLs, throws `MigrationException` when the location resolves to zero URLs.

- [ ] **Step 1: Implement the classpath source**

`src/main/java/org/lattejava/database/migration/ClasspathMigrationSource.java`:

```java
package org.lattejava.database.migration;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.lattejava.database.migration.internal.*;

final class ClasspathMigrationSource implements MigrationSource {
  private final String location;

  ClasspathMigrationSource(String location) {
    String normalized = location.strip();
    while (normalized.startsWith("/")) {
      normalized = normalized.substring(1);
    }
    while (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    this.location = normalized;
  }

  @Override
  public List<Migration> load() throws MigrationException {
    ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
    if (classLoader == null) {
      classLoader = ClasspathMigrationSource.class.getClassLoader();
    }

    List<Migration> migrations = new ArrayList<>();
    boolean found = false;
    try {
      Enumeration<URL> urls = classLoader.getResources(location);
      while (urls.hasMoreElements()) {
        URL url = urls.nextElement();
        found = true;
        switch (url.getProtocol()) {
          case "file" -> MigrationSource.loadDirectory(Path.of(url.toURI()), migrations);
          case "jar" -> loadFromJar(url, migrations);
          default -> throw new MigrationException(
              "Classpath location [" + location + "] resolved to unsupported URL [" + url + "]");
        }
      }
    } catch (IOException | URISyntaxException e) {
      throw new MigrationException("Unable to read migrations from classpath location [" + location + "]", e);
    }

    if (!found) {
      throw new MigrationException("Classpath location [" + location + "] does not exist");
    }
    return migrations;
  }

  private void loadFromJar(URL url, List<Migration> into) throws IOException, MigrationException {
    JarURLConnection connection = (JarURLConnection) url.openConnection();
    connection.setUseCaches(false);
    String prefix = location + "/";
    try (JarFile jar = connection.getJarFile()) {
      Enumeration<JarEntry> entries = jar.entries();
      while (entries.hasMoreElements()) {
        JarEntry entry = entries.nextElement();
        String name = entry.getName();
        if (entry.isDirectory() || !name.startsWith(prefix)) {
          continue;
        }
        String fileName = name.substring(prefix.length());
        if (fileName.contains("/") || !fileName.endsWith(".sql")) {
          continue;
        }
        try (InputStream in = jar.getInputStream(entry)) {
          into.add(MigrationSource.toMigration(fileName, in.readAllBytes()));
        }
      }
    }
  }
}
```

- [ ] **Step 2: Verify the build**

Run: `latte build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Add classpath migration source (file: and jar: URLs)"
```

---

### Task 5: Dialects — detection, locking, splitter capabilities

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/Dialect.java`
- Create: `src/main/java/org/lattejava/database/migration/PostgreSQLDialect.java`
- Create: `src/main/java/org/lattejava/database/migration/MySQLDialect.java`
- Create: `src/main/java/org/lattejava/database/migration/GenericDialect.java`

**Interfaces:**
- Consumes: `MigrationException` (Task 3).
- Produces (all package-private): abstract `Dialect` with
  - `static Dialect detect(DatabaseMetaData metaData) throws SQLException`
  - `abstract void lock(Connection connection, String table) throws SQLException, MigrationException`
  - `abstract void unlock(Connection connection, String table) throws SQLException`
  - capability flags, all defaulting to `false`: `perMigrationGuard()`, `dollarQuoting()`, `eStrings()`, `nestedBlockComments()`, `backslashEscapes()`, `hashComments()`, `backticks()`, `delimiterDirective()`.

Note: the spec's dialect table lists H2 and Generic separately, but their behavior is identical (no session lock, standard splitter rules), so H2 maps to `GenericDialect` — there is no H2-specific code to write.

- [ ] **Step 1: Create the abstract Dialect**

`src/main/java/org/lattejava/database/migration/Dialect.java`:

```java
package org.lattejava.database.migration;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;

import org.lattejava.database.migration.internal.*;

abstract class Dialect {
  static Dialect detect(DatabaseMetaData metaData) throws SQLException {
    String product = metaData.getDatabaseProductName();
    String name = product == null ? "" : product.toLowerCase(Locale.ROOT);
    if (name.contains("postgresql")) {
      return new PostgreSQLDialect();
    }
    if (name.contains("mysql") || name.contains("mariadb")) {
      return new MySQLDialect();
    }
    return new GenericDialect(); // H2, HSQLDB, and anything else ANSI-ish
  }

  /**
   * Acquires the cross-JVM migration lock. Called before the version table is created, so
   * implementations must not depend on any table existing. Waits indefinitely.
   */
  abstract void lock(Connection connection, String table) throws SQLException, MigrationException;

  abstract void unlock(Connection connection, String table) throws SQLException;

  /** True when there is no session-scoped lock and each migration must re-check under FOR UPDATE. */
  boolean perMigrationGuard() {
    return false;
  }

  boolean dollarQuoting() {
    return false;
  }

  boolean eStrings() {
    return false;
  }

  boolean nestedBlockComments() {
    return false;
  }

  boolean backslashEscapes() {
    return false;
  }

  boolean hashComments() {
    return false;
  }

  boolean backticks() {
    return false;
  }

  boolean delimiterDirective() {
    return false;
  }
}
```

- [ ] **Step 2: Create the PostgreSQL dialect**

`src/main/java/org/lattejava/database/migration/PostgreSQLDialect.java`:

```java
package org.lattejava.database.migration;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import org.lattejava.database.migration.internal.*;

final class PostgreSQLDialect extends Dialect {
  @Override
  void lock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_lock(?)", table);
  }

  @Override
  void unlock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_unlock(?)", table);
  }

  @Override
  boolean dollarQuoting() {
    return true;
  }

  @Override
  boolean eStrings() {
    return true;
  }

  @Override
  boolean nestedBlockComments() {
    return true;
  }

  private void execute(Connection connection, String sql, String table) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, lockKey(table));
      statement.executeQuery().close();
    }
  }

  // First 8 bytes of SHA-256 of the table name, as the advisory lock's 64-bit key
  static long lockKey(String table) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(table.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.wrap(hash).getLong();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a mandatory JDK algorithm", e);
    }
  }
}
```

- [ ] **Step 3: Create the MySQL dialect**

`src/main/java/org/lattejava/database/migration/MySQLDialect.java`:

```java
package org.lattejava.database.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.lattejava.database.migration.internal.*;

final class MySQLDialect extends Dialect {
  @Override
  void lock(Connection connection, String table) throws SQLException, MigrationException {
    // Negative timeout means wait forever (MySQL and MariaDB)
    try (PreparedStatement statement = connection.prepareStatement("SELECT GET_LOCK(?, -1)")) {
      statement.setString(1, lockName(table));
      try (ResultSet result = statement.executeQuery()) {
        if (!result.next() || result.getInt(1) != 1) {
          throw new MigrationException("Unable to acquire the MySQL migration lock [" + lockName(table) + "]");
        }
      }
    }
  }

  @Override
  void unlock(Connection connection, String table) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement("SELECT RELEASE_LOCK(?)")) {
      statement.setString(1, lockName(table));
      statement.executeQuery().close();
    }
  }

  @Override
  boolean backslashEscapes() {
    return true;
  }

  @Override
  boolean hashComments() {
    return true;
  }

  @Override
  boolean backticks() {
    return true;
  }

  @Override
  boolean delimiterDirective() {
    return true;
  }

  // MySQL lock names are limited to 64 characters
  private static String lockName(String table) {
    String name = table + ".migration";
    return name.length() <= 64 ? name : name.substring(name.length() - 64);
  }
}
```

- [ ] **Step 4: Create the generic dialect**

`src/main/java/org/lattejava/database/migration/GenericDialect.java`:

```java
package org.lattejava.database.migration;

import java.sql.Connection;

import org.lattejava.database.migration.internal.*;

/**
 * H2, HSQLDB, and unknown databases. There is no session-scoped lock, so mutual exclusion is
 * best-effort: each migration's transaction re-checks the version table under
 * {@code SELECT ... FOR UPDATE}, and the primary key on {@code version} is the hard backstop.
 */
final class GenericDialect extends Dialect {
  @Override
  void lock(Connection connection, String table) {
    // No session-scoped lock available
  }

  @Override
  void unlock(Connection connection, String table) {
    // Nothing to release
  }

  @Override
  boolean perMigrationGuard() {
    return true;
  }
}
```

- [ ] **Step 5: Verify the build**

Run: `latte build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 6: Commit**

```bash
git add -A
git commit -m "Add dialects: detection, advisory locks, splitter capability flags"
```

---

### Task 6: SQLScriptParser — dialect-aware statement splitter

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/SQLStatement.java`
- Create: `src/main/java/org/lattejava/database/migration/SQLScriptParser.java`

**Interfaces:**
- Consumes: `Dialect` capability flags (Task 5).
- Produces (package-private):
  - `record SQLStatement(String sql, int index, int line)` — trimmed statement text, 0-based index, 1-based source line of the statement's first meaningful character.
  - `final class SQLScriptParser` — `static List<SQLStatement> parse(String script, Dialect dialect)`.

Splitting rules (from the spec): `;` terminator at top level; `--` line comments everywhere plus `#` on MySQL; block comments (nested on PostgreSQL); `'…'` with `''` doubling; `"…"` identifiers; backticks and backslash escapes on MySQL; `$tag$…$tag$` and `E'…'` on PostgreSQL; client-side `DELIMITER <token>` directives on MySQL (recognized at line start between statements, never sent to the server); comment-only/whitespace-only fragments are dropped; statement text keeps its original interior formatting.

- [ ] **Step 1: Create SQLStatement**

`src/main/java/org/lattejava/database/migration/SQLStatement.java`:

```java
package org.lattejava.database.migration;

record SQLStatement(String sql, int index, int line) {
}
```

- [ ] **Step 2: Implement the parser**

`src/main/java/org/lattejava/database/migration/SQLScriptParser.java`:

```java
package org.lattejava.database.migration;

import java.util.ArrayList;
import java.util.List;

import org.lattejava.database.migration.internal.*;

final class SQLScriptParser {
  private SQLScriptParser() {
  }

  static List<SQLStatement> parse(String script, Dialect dialect) {
    List<SQLStatement> statements = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    String delimiter = ";";
    boolean meaningful = false; // current fragment has non-comment, non-whitespace content
    boolean lineStart = true;   // nothing but whitespace seen on the current source line
    int line = 1;
    int statementLine = 1;
    int index = 0;
    int i = 0;
    int n = script.length();

    while (i < n) {
      char c = script.charAt(i);

      // MySQL client-side DELIMITER directive (line start, between statements, never sent)
      if (dialect.delimiterDirective() && lineStart && !meaningful && isDelimiterDirective(script, i)) {
        int eol = indexOrEnd(script, i);
        String token = script.substring(i + "DELIMITER".length(), eol).trim();
        delimiter = token.isEmpty() ? ";" : token;
        current.setLength(0);
        i = eol;
        continue;
      }

      // Statement terminator (";" or the active DELIMITER token)
      if (script.startsWith(delimiter, i)) {
        if (meaningful) {
          statements.add(new SQLStatement(current.toString().trim(), index++, statementLine));
        }
        current.setLength(0);
        meaningful = false;
        lineStart = false;
        i += delimiter.length();
        continue;
      }

      // Line comments: -- everywhere, # on MySQL
      if ((c == '-' && next(script, i) == '-') || (c == '#' && dialect.hashComments())) {
        int eol = indexOrEnd(script, i);
        current.append(script, i, eol);
        i = eol;
        continue;
      }

      // Block comments, nested on PostgreSQL
      if (c == '/' && next(script, i) == '*') {
        int j = i + 2;
        int depth = 1;
        while (j < n && depth > 0) {
          char d = script.charAt(j);
          if (d == '\n') {
            line++;
          } else if (d == '/' && next(script, j) == '*' && dialect.nestedBlockComments()) {
            depth++;
            j++;
          } else if (d == '*' && next(script, j) == '/') {
            depth--;
            j++;
          }
          j++;
        }
        current.append(script, i, j);
        i = j;
        continue;
      }

      // Dollar-quoted strings (PostgreSQL): $$...$$ or $tag$...$tag$
      if (c == '$' && dialect.dollarQuoting()) {
        int tagEnd = dollarTagEnd(script, i);
        if (tagEnd != -1) {
          String tag = script.substring(i, tagEnd + 1);
          int close = script.indexOf(tag, tagEnd + 1);
          int end = close == -1 ? n : close + tag.length();
          if (!meaningful) {
            meaningful = true;
            statementLine = line;
          }
          line += countLines(script, i, end);
          current.append(script, i, end);
          lineStart = false;
          i = end;
          continue;
        }
        // Not a dollar quote (e.g. a lone $) — fall through to the plain-character case
      }

      // Quoted strings and identifiers: '...', "...", and `...` on MySQL
      if (c == '\'' || c == '"' || (c == '`' && dialect.backticks())) {
        boolean backslashes = (c != '`' && dialect.backslashEscapes())
            || (c == '\'' && dialect.eStrings() && isEStringPrefix(current));
        int j = i + 1;
        while (j < n) {
          char d = script.charAt(j);
          if (d == '\\' && backslashes) {
            j += 2; // skip the escaped character
          } else if (d == c && next(script, j) == c) {
            j += 2; // doubled quote ('' "" ``)
          } else if (d == c) {
            j++;
            break;
          } else {
            j++;
          }
        }
        int end = Math.min(j, n);
        if (!meaningful) {
          meaningful = true;
          statementLine = line;
        }
        line += countLines(script, i, end);
        current.append(script, i, end);
        lineStart = false;
        i = end;
        continue;
      }

      // Plain character
      if (c == '\n') {
        line++;
        lineStart = true;
      } else if (!Character.isWhitespace(c)) {
        if (!meaningful) {
          meaningful = true;
          statementLine = line;
        }
        lineStart = false;
      }
      current.append(c);
      i++;
    }

    if (meaningful) {
      statements.add(new SQLStatement(current.toString().trim(), index, statementLine));
    }
    return statements;
  }

  private static char next(String s, int i) {
    return i + 1 < s.length() ? s.charAt(i + 1) : '\0';
  }

  private static int indexOrEnd(String s, int from) {
    int i = s.indexOf('\n', from);
    return i == -1 ? s.length() : i;
  }

  private static int countLines(String s, int from, int to) {
    int count = 0;
    for (int i = from; i < to; i++) {
      if (s.charAt(i) == '\n') {
        count++;
      }
    }
    return count;
  }

  private static boolean isDelimiterDirective(String script, int i) {
    int after = i + "DELIMITER".length();
    return script.regionMatches(true, i, "DELIMITER", 0, "DELIMITER".length())
        && after < script.length()
        && (script.charAt(after) == ' ' || script.charAt(after) == '\t');
  }

  // Returns the index of the closing $ of the opening tag ($$ or $tag$), or -1 if not a dollar quote
  private static int dollarTagEnd(String script, int start) {
    int n = script.length();
    int j = start + 1;
    if (j < n && script.charAt(j) == '$') {
      return j;
    }
    if (j < n && (Character.isLetter(script.charAt(j)) || script.charAt(j) == '_')) {
      j++;
      while (j < n && (Character.isLetterOrDigit(script.charAt(j)) || script.charAt(j) == '_')) {
        j++;
      }
      if (j < n && script.charAt(j) == '$') {
        return j;
      }
    }
    return -1;
  }

  // True when the character before a ' is a standalone E/e (PostgreSQL escape-string prefix)
  private static boolean isEStringPrefix(StringBuilder current) {
    int length = current.length();
    if (length == 0 || (current.charAt(length - 1) != 'E' && current.charAt(length - 1) != 'e')) {
      return false;
    }
    if (length == 1) {
      return true;
    }
    char before = current.charAt(length - 2);
    return !Character.isLetterOrDigit(before) && before != '_' && before != '"';
  }
}
```

- [ ] **Step 3: Verify the build**

Run: `latte build`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 4: Commit**

```bash
git add -A
git commit -m "Add SQLScriptParser: dialect-aware statement splitter"
```

---

### Task 7: Migrator + H2 happy-path integration tests

**Files:**
- Create: `src/main/java/org/lattejava/database/migration/Migrator.java`
- Test: `src/test/java/org/lattejava/database/tests/TestDatabases.java`
- Test: `src/test/java/org/lattejava/database/tests/MigratorTestSupport.java`
- Test: `src/test/java/org/lattejava/database/tests/H2MigratorTest.java`

**Interfaces:**
- Consumes: everything from Tasks 2–6.
- Produces:
  - `public class Migrator` — constructors `(Connection, Path)`, `(Connection, Path, String)`, `(Connection, String)`, `(Connection, String, String)`; method `public List<Version> migrate() throws MigrationException`. Table name defaults to `versions`. Never closes the connection; restores its original autoCommit.
  - Test helpers: `TestDatabases.h2()/postgresql()/mysql()` returning `Connection` (SkipException when PG/MySQL unreachable); `MigratorTestSupport.write(Path dir, String name, String contents)`, `MigratorTestSupport.sha256(Path file)`, `MigratorTestSupport.rows(Connection, String sql)` returning `List<List<String>>`.

- [ ] **Step 1: Write the failing tests**

`src/test/java/org/lattejava/database/tests/TestDatabases.java`:

```java
package org.lattejava.database.tests;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicInteger;

import org.testng.SkipException;

final class TestDatabases {
  private static final AtomicInteger counter = new AtomicInteger();

  private TestDatabases() {
  }

  static Connection h2() throws SQLException {
    // A unique in-memory database per call; DB_CLOSE_DELAY keeps it alive until the JVM exits
    return DriverManager.getConnection(
        "jdbc:h2:mem:migrator_test_" + counter.incrementAndGet() + ";DB_CLOSE_DELAY=-1", "sa", "");
  }

  static Connection postgresql() {
    return connect("PostgreSQL",
        env("MIGRATION_TEST_PG_URL", "jdbc:postgresql://localhost:5432/migration_test"),
        env("MIGRATION_TEST_PG_USER", "postgres"),
        env("MIGRATION_TEST_PG_PASSWORD", "postgres"));
  }

  static Connection mysql() {
    return connect("MySQL",
        env("MIGRATION_TEST_MYSQL_URL", "jdbc:mysql://localhost:3306/migration_test"),
        env("MIGRATION_TEST_MYSQL_USER", "root"),
        env("MIGRATION_TEST_MYSQL_PASSWORD", "mysql"));
  }

  private static Connection connect(String name, String url, String user, String password) {
    try {
      return DriverManager.getConnection(url, user, password);
    } catch (SQLException e) {
      throw new SkipException(name + " is not reachable at [" + url
          + "] - start it locally or in Docker to run these tests (" + e.getMessage() + ")");
    }
  }

  private static String env(String name, String defaultValue) {
    String value = System.getenv(name);
    return value == null || value.isBlank() ? defaultValue : value;
  }
}
```

`src/test/java/org/lattejava/database/tests/MigratorTestSupport.java`:

```java
package org.lattejava.database.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

final class MigratorTestSupport {
  private MigratorTestSupport() {
  }

  static Path tempDir() throws IOException {
    return Files.createTempDirectory("migrations");
  }

  static void write(Path dir, String name, String contents) throws IOException {
    Files.writeString(dir.resolve(name), contents);
  }

  static String sha256(Path file) throws IOException, NoSuchAlgorithmException {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  /** Runs a query and returns every row as a list of column string values. */
  static List<List<String>> rows(Connection connection, String sql) throws SQLException {
    List<List<String>> results = new ArrayList<>();
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {
      int columns = resultSet.getMetaData().getColumnCount();
      while (resultSet.next()) {
        List<String> row = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
          row.add(resultSet.getString(i));
        }
        results.add(row);
      }
    }
    return results;
  }
}
```

`src/test/java/org/lattejava/database/tests/H2MigratorTest.java` (happy-path half; failure scenarios come in Task 8):

```java
package org.lattejava.database.tests;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;

import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.sha256;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;

public class H2MigratorTest {
  @Test
  public void appliesMigrationsInSemVerOrder() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        CREATE TABLE test_data (id INT PRIMARY KEY, marker VARCHAR(50));
        INSERT INTO test_data VALUES (1, '1.0.0');
        """);
    // 1.10.0 updates the row 1.2.0 inserted - proves 1.2.0 ran first despite lexical order
    write(dir, "1.2.0.sql", "INSERT INTO test_data VALUES (2, '1.2.0');");
    write(dir, "1.10.0.sql", "UPDATE test_data SET marker = 'updated-by-1.10.0' WHERE id = 2;");

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = new Migrator(connection, dir).migrate();

      assertEquals(applied, List.of(Version.parse("1.0.0"), Version.parse("1.2.0"), Version.parse("1.10.0")));
      assertEquals(rows(connection, "SELECT marker FROM test_data ORDER BY id"),
          List.of(List.of("1.0.0"), List.of("updated-by-1.10.0")));

      List<List<String>> versions = rows(connection,
          "SELECT version, checksum, installed_instant FROM versions ORDER BY version");
      assertEquals(versions.size(), 3);
      // Row order here is lexical (1.0.0, 1.10.0, 1.2.0) because it is just for lookup
      assertEquals(versions.get(0).get(0), "1.0.0");
      assertEquals(versions.get(0).get(1), sha256(dir.resolve("1.0.0.sql")));
      assertEquals(versions.get(1).get(0), "1.10.0");
      assertEquals(versions.get(1).get(1), sha256(dir.resolve("1.10.0.sql")));
      assertEquals(versions.get(2).get(0), "1.2.0");
      assertEquals(versions.get(2).get(1), sha256(dir.resolve("1.2.0.sql")));
      assertTrue(Long.parseLong(versions.get(0).get(2)) > 0);
    }
  }

  @Test
  public void secondRunIsANoOp() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE noop_data (id INT PRIMARY KEY);");

    try (Connection connection = TestDatabases.h2()) {
      Migrator migrator = new Migrator(connection, dir);
      assertEquals(migrator.migrate(), List.of(Version.parse("1.0.0")));
      assertEquals(migrator.migrate(), List.of());
      assertEquals(rows(connection, "SELECT version FROM versions").size(), 1);
    }
  }

  @Test
  public void customTableName() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE custom_data (id INT PRIMARY KEY);");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir, "schema_versions").migrate();
      assertEquals(rows(connection, "SELECT version FROM schema_versions"), List.of(List.of("1.0.0")));
    }
  }

  @Test
  public void restoresAutoCommit() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE ac_data (id INT PRIMARY KEY);");

    try (Connection connection = TestDatabases.h2()) {
      connection.setAutoCommit(false);
      new Migrator(connection, dir).migrate();
      assertEquals(connection.getAutoCommit(), false);
    }
  }

  @Test
  public void preReleaseSortsBeforeRelease() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0-beta.1.sql", "CREATE TABLE pre_data (id INT PRIMARY KEY);");
    write(dir, "1.0.0.sql", "INSERT INTO pre_data VALUES (1);");

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = new Migrator(connection, dir).migrate();
      assertEquals(applied, List.of(Version.parse("1.0.0-beta.1"), Version.parse("1.0.0")));
    }
  }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `latte test`
Expected: compile failure — `Migrator` does not exist.

- [ ] **Step 3: Implement Migrator**

`src/main/java/org/lattejava/database/migration/Migrator.java`:

```java
package org.lattejava.database.migration;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import org.lattejava.database.migration.internal.*;

/**
 * Applies SQL migration scripts in SemVer order and records each applied version in a version
 * table (default name {@code versions}) together with the script's SHA-256 checksum and the
 * time it was applied (epoch milliseconds UTC).
 *
 * <p>Migrations are files named {@code <semver>.sql} (e.g. {@code 1.36.3.sql}) loaded from a
 * directory or a classpath location. Previously applied migrations are verified against their
 * recorded checksums before anything runs; a mismatch raises {@link ChecksumException}.
 * Concurrent JVMs are serialized with a session advisory lock on PostgreSQL and MySQL/MariaDB,
 * and best-effort {@code SELECT ... FOR UPDATE} plus the primary key elsewhere.
 *
 * <p>The caller owns the {@link Connection}: it is never closed, and its original autoCommit
 * state is restored before this class returns or throws.
 */
public class Migrator {
  private final Connection connection;
  private final MigrationSource source;
  private final String table;

  /** Migrates from a directory, recording versions in the {@code versions} table. */
  public Migrator(Connection connection, Path directory) {
    this(connection, new DirectoryMigrationSource(directory), "versions");
  }

  /** Migrates from a directory, recording versions in the named table. */
  public Migrator(Connection connection, Path directory, String table) {
    this(connection, new DirectoryMigrationSource(directory), table);
  }

  /** Migrates from a classpath location (e.g. {@code db/migrations}). */
  public Migrator(Connection connection, String classpathLocation) {
    this(connection, new ClasspathMigrationSource(classpathLocation), "versions");
  }

  /** Migrates from a classpath location, recording versions in the named table. */
  public Migrator(Connection connection, String classpathLocation, String table) {
    this(connection, new ClasspathMigrationSource(classpathLocation), table);
  }

  private Migrator(Connection connection, MigrationSource source, String table) {
    this.connection = Objects.requireNonNull(connection, "connection");
    this.source = source;
    this.table = Objects.requireNonNull(table, "table");
  }

  /**
   * Runs the migration: verifies checksums of applied migrations, then applies each pending
   * migration in its own transaction.
   *
   * @return the versions applied by this run, in application order (empty when up to date)
   * @throws ChecksumException  if an applied migration's file is missing or was modified
   * @throws MigrationException if the run fails for any other reason
   */
  public List<Version> migrate() throws MigrationException {
    boolean originalAutoCommit;
    Dialect dialect;
    try {
      originalAutoCommit = connection.getAutoCommit();
      connection.setAutoCommit(true);
      dialect = Dialect.detect(connection.getMetaData());
    } catch (SQLException e) {
      throw new MigrationException("Unable to inspect the database connection", e);
    }

    List<Version> applied = new ArrayList<>();
    MigrationException failure = null;
    boolean locked = false;
    try {
      dialect.lock(connection, table);
      locked = true;
      ensureTable();

      Map<Version, String> recorded = loadRecordedVersions();
      List<Migration> migrations = loadMigrations();
      verifyChecksums(recorded, migrations);

      for (Migration migration : pending(recorded, migrations)) {
        if (apply(dialect, migration)) {
          applied.add(migration.version());
        }
      }
    } catch (MigrationException e) {
      failure = e;
    } catch (SQLException e) {
      failure = new MigrationException("Migration failed", e);
    } finally {
      try {
        connection.setAutoCommit(true);
        if (locked) {
          dialect.unlock(connection, table);
        }
        connection.setAutoCommit(originalAutoCommit);
      } catch (SQLException e) {
        if (failure == null) {
          failure = new MigrationException("Unable to release the migration lock", e);
        } else {
          failure.addSuppressed(e);
        }
      }
    }

    if (failure != null) {
      throw failure;
    }
    return applied;
  }

  private void ensureTable() throws SQLException, MigrationException {
    if (tableExists()) {
      return;
    }
    try (Statement statement = connection.createStatement()) {
      statement.execute("CREATE TABLE " + table + " (version VARCHAR(255) NOT NULL PRIMARY KEY, "
          + "checksum CHAR(64) NOT NULL, installed_instant BIGINT NOT NULL)");
    } catch (SQLException e) {
      // On dialects without an up-front lock, another JVM may have won the creation race
      if (!tableExists()) {
        throw new MigrationException("Unable to create the version table [" + table + "]", e);
      }
    }
  }

  private boolean tableExists() throws SQLException {
    DatabaseMetaData metaData = connection.getMetaData();
    for (String candidate : new String[]{table, table.toUpperCase(), table.toLowerCase()}) {
      try (ResultSet tables = metaData.getTables(null, null, candidate, new String[]{"TABLE"})) {
        if (tables.next()) {
          return true;
        }
      }
    }
    return false;
  }

  private Map<Version, String> loadRecordedVersions() throws SQLException, MigrationException {
    Map<Version, String> recorded = new HashMap<>();
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery("SELECT version, checksum FROM " + table)) {
      while (resultSet.next()) {
        String version = resultSet.getString(1);
        try {
          recorded.put(Version.parse(version), resultSet.getString(2));
        } catch (IllegalArgumentException e) {
          throw new MigrationException(
              "The [" + table + "] table contains a row with an invalid version [" + version + "]", e);
        }
      }
    }
    return recorded;
  }

  private List<Migration> loadMigrations() throws MigrationException {
    List<Migration> migrations = new ArrayList<>(source.load());
    migrations.sort(Comparator.comparing(Migration::version));
    for (int i = 1; i < migrations.size(); i++) {
      if (migrations.get(i - 1).version().compareTo(migrations.get(i).version()) == 0) {
        throw new MigrationException("Two migrations have the same version [" + migrations.get(i).version() + "]");
      }
    }
    return migrations;
  }

  private void verifyChecksums(Map<Version, String> recorded, List<Migration> migrations)
      throws ChecksumException {
    Map<Version, Migration> byVersion = new HashMap<>();
    for (Migration migration : migrations) {
      byVersion.put(migration.version(), migration);
    }

    List<String> problems = new ArrayList<>();
    recorded.entrySet().stream()
            .sorted(Map.Entry.comparingByKey())
            .forEach(entry -> {
              Migration migration = byVersion.get(entry.getKey());
              if (migration == null) {
                problems.add("[" + entry.getKey() + "] was applied but its migration file no longer exists");
              } else if (!migration.checksum().equals(entry.getValue())) {
                problems.add("[" + entry.getKey() + "] checksum mismatch - recorded [" + entry.getValue()
                    + "] but the file is now [" + migration.checksum() + "]");
              }
            });

    if (!problems.isEmpty()) {
      throw new ChecksumException("Migration checksum verification failed:\n" + String.join("\n", problems));
    }
  }

  private List<Migration> pending(Map<Version, String> recorded, List<Migration> migrations)
      throws MigrationException {
    List<Migration> pending = migrations.stream()
                                        .filter(migration -> !recorded.containsKey(migration.version()))
                                        .toList();
    if (!recorded.isEmpty() && !pending.isEmpty()) {
      Version max = Collections.max(recorded.keySet());
      List<String> outOfOrder = pending.stream()
                                       .filter(migration -> migration.version().compareTo(max) < 0)
                                       .map(migration -> migration.version().toString())
                                       .toList();
      if (!outOfOrder.isEmpty()) {
        throw new MigrationException("Out-of-order migrations " + outOfOrder
            + " have versions lower than the highest applied version [" + max + "]");
      }
    }
    return pending;
  }

  private boolean apply(Dialect dialect, Migration migration) throws SQLException, MigrationException {
    connection.setAutoCommit(false);
    try {
      if (dialect.perMigrationGuard() && guardFindsVersion(migration.version())) {
        connection.rollback();
        return false; // another JVM applied it while we were running
      }

      for (SQLStatement statement : SQLScriptParser.parse(migration.contents(), dialect)) {
        try (Statement s = connection.createStatement()) {
          s.execute(statement.sql());
        } catch (SQLException e) {
          throw new MigrationException("Migration [" + migration.version() + "] failed at statement ["
              + statement.index() + "] (line " + statement.line() + "): " + firstLine(statement.sql()), e);
        }
      }

      try (PreparedStatement insert = connection.prepareStatement(
          "INSERT INTO " + table + " (version, checksum, installed_instant) VALUES (?, ?, ?)")) {
        insert.setString(1, migration.version().toString());
        insert.setString(2, migration.checksum());
        insert.setLong(3, Instant.now().toEpochMilli());
        insert.executeUpdate();
      }

      connection.commit();
      return true;
    } catch (SQLException | MigrationException e) {
      try {
        connection.rollback();
      } catch (SQLException rollbackFailure) {
        e.addSuppressed(rollbackFailure);
      }
      throw e;
    } finally {
      connection.setAutoCommit(true);
    }
  }

  private boolean guardFindsVersion(Version version) throws SQLException {
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery("SELECT version FROM " + table + " FOR UPDATE")) {
      while (resultSet.next()) {
        if (version.toString().equals(resultSet.getString(1))) {
          return true;
        }
      }
    }
    return false;
  }

  private static String firstLine(String sql) {
    int newline = sql.indexOf('\n');
    return newline == -1 ? sql : sql.substring(0, newline) + " ...";
  }
}
```

- [ ] **Step 4: Run the tests to verify they pass**

Run: `latte test`
Expected: PASS — VersionTest and all five H2MigratorTest methods green.

- [ ] **Step 5: Commit**

```bash
git add -A
git commit -m "Add Migrator with H2 happy-path integration tests"
```

---

### Task 8: H2 failure-scenario and parser-torture tests

**Files:**
- Modify: `src/test/java/org/lattejava/database/tests/H2MigratorTest.java` (append test methods)

**Interfaces:**
- Consumes: `Migrator`, `ChecksumException`, `MigrationException`, test helpers (Task 7).
- Produces: verified failure behavior. This task is test-only; if a test exposes a production bug, fix the production code in this task and note it in the commit message.

- [ ] **Step 1: Append the failure-scenario tests**

Append to `H2MigratorTest` (add imports `org.lattejava.database.migration.ChecksumException`, `org.lattejava.database.migration.MigrationException`, `java.nio.file.Files`, `java.sql.Statement`, and `org.testng.Assert.assertThrows`, `org.testng.Assert.expectThrows`, `org.testng.Assert.fail`):

```java
  @Test
  public void modifiedMigrationFailsChecksum_reportingAllMismatches() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE cs_data (id INT PRIMARY KEY);");
    write(dir, "1.1.0.sql", "INSERT INTO cs_data VALUES (1);");
    write(dir, "1.2.0.sql", "INSERT INTO cs_data VALUES (2);");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir).migrate();

      // Modify two already-applied files - both must be reported together
      write(dir, "1.0.0.sql", "CREATE TABLE cs_data (id INT PRIMARY KEY); -- edited");
      write(dir, "1.1.0.sql", "INSERT INTO cs_data VALUES (99);");

      ChecksumException e = expectThrows(ChecksumException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("[1.0.0]"), e.getMessage());
      assertTrue(e.getMessage().contains("[1.1.0]"), e.getMessage());
    }
  }

  @Test
  public void deletedMigrationFailsChecksum() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE del_data (id INT PRIMARY KEY);");
    write(dir, "1.1.0.sql", "INSERT INTO del_data VALUES (1);");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir).migrate();
      Files.delete(dir.resolve("1.0.0.sql"));

      ChecksumException e = expectThrows(ChecksumException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("no longer exists"), e.getMessage());
    }
  }

  @Test
  public void outOfOrderMigrationFails() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE ooo_data (id INT PRIMARY KEY);");
    write(dir, "2.0.0.sql", "INSERT INTO ooo_data VALUES (1);");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir).migrate();
      write(dir, "1.5.0.sql", "INSERT INTO ooo_data VALUES (2);");

      MigrationException e = expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("Out-of-order"), e.getMessage());
      assertTrue(e.getMessage().contains("1.5.0"), e.getMessage());
    }
  }

  @Test
  public void invalidFileNameFails() throws Exception {
    Path dir = tempDir();
    write(dir, "not-a-version.sql", "SELECT 1;");

    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("not-a-version.sql"), e.getMessage());
    }
  }

  @Test
  public void buildMetadataInFileNameFails() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0+build.sql", "SELECT 1;");

    try (Connection connection = TestDatabases.h2()) {
      assertThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
    }
  }

  @Test
  public void unparseableVersionRowFails() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE upv_data (id INT PRIMARY KEY);");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir).migrate();
      try (Statement statement = connection.createStatement()) {
        statement.execute("INSERT INTO versions VALUES ('garbage', 'x', 0)");
      }

      MigrationException e = expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("garbage"), e.getMessage());
    }
  }

  @Test
  public void failingStatementRecordsNoVersionRow() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", "CREATE TABLE fail_data (id INT PRIMARY KEY);");
    write(dir, "1.1.0.sql", """
        INSERT INTO fail_data VALUES (1);
        INSERT INTO does_not_exist VALUES (1);
        """);

    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
      assertTrue(e.getMessage().contains("[1.1.0]"), e.getMessage());
      assertTrue(e.getMessage().contains("statement [1]"), e.getMessage());
      // 1.0.0 committed; 1.1.0 must not be recorded
      assertEquals(rows(connection, "SELECT version FROM versions"), List.of(List.of("1.0.0")));
    }
  }

  @Test
  public void parserTortureScript() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        -- line comment; with a semicolon and 'a quote'
        /* block comment; with ; semicolons */
        CREATE TABLE torture (id INT PRIMARY KEY, val VARCHAR(200));
        INSERT INTO torture VALUES (1, 'multi
        line; it''s got a doubled quote');
        CREATE TABLE "odd;name" (id INT PRIMARY KEY);
        INSERT INTO torture VALUES (2, 'no trailing semicolon')""");

    try (Connection connection = TestDatabases.h2()) {
      new Migrator(connection, dir).migrate();
      assertEquals(rows(connection, "SELECT val FROM torture ORDER BY id"),
          List.of(List.of("multi\nline; it's got a doubled quote"), List.of("no trailing semicolon")));
    }
  }
```

- [ ] **Step 2: Run the tests**

Run: `latte test`
Expected: PASS. If any test fails, debug the production code (most likely `SQLScriptParser` or `Migrator.verifyChecksums`), fix it, and re-run until green.

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Add H2 failure-scenario and parser-torture integration tests"
```

---

### Task 9: Classpath source integration tests

**Files:**
- Test: `src/test/java/org/lattejava/database/tests/ClasspathMigratorTest.java`

**Interfaces:**
- Consumes: `Migrator(Connection, String)` classpath constructor, test helpers.
- Produces: verified classpath loading from exploded directories and jars. Tests build their own `URLClassLoader` and install it as the context class loader — this avoids any dependency on how latte lays out test resources, and exercises both `file:` and `jar:` URL paths deterministically.

- [ ] **Step 1: Write the tests**

`src/test/java/org/lattejava/database/tests/ClasspathMigratorTest.java`:

```java
package org.lattejava.database.tests;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.lattejava.database.migration.MigrationException;
import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class ClasspathMigratorTest {
  @Test
  public void loadsFromExplodedClasspathDirectory() throws Exception {
    Path root = tempDir();
    Path migrations = Files.createDirectories(root.resolve("db/migration"));
    write(migrations, "1.0.0.sql", "CREATE TABLE cp_data (id INT PRIMARY KEY);");
    write(migrations, "1.1.0.sql", "INSERT INTO cp_data VALUES (1);");

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = withClassLoader(new URL[]{root.toUri().toURL()},
          () -> new Migrator(connection, "db/migration").migrate());
      assertEquals(applied, List.of(Version.parse("1.0.0"), Version.parse("1.1.0")));
      assertEquals(rows(connection, "SELECT id FROM cp_data"), List.of(List.of("1")));
    }
  }

  @Test
  public void loadsFromJar() throws Exception {
    Path jar = tempDir().resolve("migrations.jar");
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
      // Directory entries are required for the classloader to resolve the location URL
      out.putNextEntry(new JarEntry("db/"));
      out.closeEntry();
      out.putNextEntry(new JarEntry("db/migration/"));
      out.closeEntry();
      addEntry(out, "db/migration/1.0.0.sql", "CREATE TABLE jar_data (id INT PRIMARY KEY);");
      addEntry(out, "db/migration/1.1.0.sql", "INSERT INTO jar_data VALUES (1);");
    }

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = withClassLoader(new URL[]{jar.toUri().toURL()},
          () -> new Migrator(connection, "db/migration").migrate());
      assertEquals(applied, List.of(Version.parse("1.0.0"), Version.parse("1.1.0")));
      assertEquals(rows(connection, "SELECT id FROM jar_data"), List.of(List.of("1")));
    }
  }

  @Test
  public void duplicateVersionsAcrossClasspathRootsFail() throws Exception {
    Path rootA = tempDir();
    Path rootB = tempDir();
    write(Files.createDirectories(rootA.resolve("db/migration")), "1.0.0.sql", "SELECT 1;");
    write(Files.createDirectories(rootB.resolve("db/migration")), "1.0.0.sql", "SELECT 2;");

    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class,
          () -> withClassLoader(new URL[]{rootA.toUri().toURL(), rootB.toUri().toURL()},
              () -> new Migrator(connection, "db/migration").migrate()));
      assertTrue(e.getMessage().contains("same version"), e.getMessage());
    }
  }

  @Test
  public void missingClasspathLocationFails() throws Exception {
    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class,
          () -> new Migrator(connection, "no/such/location").migrate());
      assertTrue(e.getMessage().contains("no/such/location"), e.getMessage());
    }
  }

  private static void addEntry(JarOutputStream out, String name, String contents) throws Exception {
    out.putNextEntry(new JarEntry(name));
    out.write(contents.getBytes());
    out.closeEntry();
  }

  private interface MigrateCall {
    List<Version> run() throws MigrationException;
  }

  private static List<Version> withClassLoader(URL[] urls, MigrateCall call) throws MigrationException {
    Thread thread = Thread.currentThread();
    ClassLoader original = thread.getContextClassLoader();
    // Parent null: only the given roots are visible, keeping the test hermetic
    try (URLClassLoader loader = new URLClassLoader(urls, null)) {
      thread.setContextClassLoader(loader);
      return call.run();
    } catch (java.io.IOException e) {
      throw new RuntimeException(e);
    } finally {
      thread.setContextClassLoader(original);
    }
  }
}
```

- [ ] **Step 2: Run the tests**

Run: `latte test`
Expected: PASS. If the jar test fails to find the location, verify the jar contains the directory entries (`db/`, `db/migration/`) — `URLClassLoader.getResources` only resolves directory locations that exist as entries.

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Add classpath source integration tests (exploded dir, jar, duplicates)"
```

---

### Task 10: PostgreSQL integration tests

**Files:**
- Test: `src/test/java/org/lattejava/database/tests/PostgreSQLMigratorTest.java`

**Interfaces:**
- Consumes: `Migrator`, `TestDatabases.postgresql()`, test helpers.
- Produces: verified PostgreSQL behavior — dollar quoting, `E''` strings, nested comments, transactional rollback, advisory-lock concurrency.

- [ ] **Step 1: Write the tests**

`src/test/java/org/lattejava/database/tests/PostgreSQLMigratorTest.java`:

```java
package org.lattejava.database.tests;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import org.lattejava.database.migration.MigrationException;
import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class PostgreSQLMigratorTest {
  private Connection connection;

  @BeforeMethod
  public void connectAndClean() throws Exception {
    connection = TestDatabases.postgresql();
    try (Statement statement = connection.createStatement()) {
      statement.execute("DROP TABLE IF EXISTS versions, pg_data, race_data CASCADE");
      statement.execute("DROP FUNCTION IF EXISTS pg_add_row()");
    }
  }

  @AfterMethod(alwaysRun = true)
  public void close() throws Exception {
    if (connection != null) {
      connection.close();
    }
  }

  @Test
  public void fullFlowWithPostgreSQLSyntax() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        /* outer comment /* nested; comment */ still in the outer comment; */
        CREATE TABLE pg_data (id INT PRIMARY KEY, val TEXT);
        INSERT INTO pg_data VALUES (1, 'it''s; a
        multiline value');
        INSERT INTO pg_data VALUES (2, E'escaped\\'quote; and a tab\\t');
        CREATE FUNCTION pg_add_row() RETURNS void AS $fn$
        BEGIN
          INSERT INTO pg_data VALUES (3, 'inserted; by the function');
        END;
        $fn$ LANGUAGE plpgsql;
        SELECT pg_add_row()""");

    List<Version> applied = new Migrator(connection, dir).migrate();
    assertEquals(applied, List.of(Version.parse("1.0.0")));
    assertEquals(rows(connection, "SELECT val FROM pg_data ORDER BY id"), List.of(
        List.of("it's; a\nmultiline value"),
        List.of("escaped'quote; and a tab\t"),
        List.of("inserted; by the function")));
  }

  @Test
  public void failedMigrationRollsBackCompletely() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        CREATE TABLE pg_data (id INT PRIMARY KEY);
        INSERT INTO does_not_exist VALUES (1);
        """);

    expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
    // Transactional DDL: the failed migration leaves no trace at all
    assertEquals(rows(connection,
        "SELECT table_name FROM information_schema.tables WHERE table_name = 'pg_data'"), List.of());
    assertEquals(rows(connection, "SELECT version FROM versions"), List.of());
  }

  @Test
  public void concurrentMigratorsApplyExactlyOnce() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        CREATE TABLE race_data (id INT PRIMARY KEY);
        SELECT pg_sleep(2);
        """);
    write(dir, "1.1.0.sql", "INSERT INTO race_data VALUES (1);");

    List<List<Version>> results = race(
        () -> { try (Connection c = TestDatabases.postgresql()) { return new Migrator(c, dir).migrate(); } },
        () -> { try (Connection c = TestDatabases.postgresql()) { return new Migrator(c, dir).migrate(); } });

    // Exactly one racer applied everything; the other blocked on the advisory lock and found nothing pending
    List<Version> all = List.of(Version.parse("1.0.0"), Version.parse("1.1.0"));
    assertTrue((results.get(0).equals(all) && results.get(1).isEmpty())
        || (results.get(1).equals(all) && results.get(0).isEmpty()), results.toString());
    assertEquals(rows(connection, "SELECT version FROM versions").size(), 2);
    assertEquals(rows(connection, "SELECT id FROM race_data"), List.of(List.of("1")));
  }

  interface Racer {
    List<Version> run() throws Exception;
  }

  static List<List<Version>> race(Racer a, Racer b) throws Exception {
    CountDownLatch start = new CountDownLatch(1);
    try (ExecutorService executor = Executors.newFixedThreadPool(2)) {
      Future<List<Version>> first = executor.submit(() -> { start.await(); return a.run(); });
      Future<List<Version>> second = executor.submit(() -> { start.await(); return b.run(); });
      start.countDown();
      return List.of(first.get(), second.get());
    }
  }
}
```

- [ ] **Step 2: Start PostgreSQL and run the tests**

```bash
docker start migration-test-pg 2>/dev/null || docker run -d --name migration-test-pg -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=migration_test -p 5432:5432 postgres:17
latte test
```

Expected: PASS (or SKIP with a clear message if Docker is unavailable — but run these for real before considering the task done; note in the commit if they could not be run).

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Add PostgreSQL integration tests: syntax, rollback, advisory-lock concurrency"
```

---

### Task 11: MySQL integration tests

**Files:**
- Test: `src/test/java/org/lattejava/database/tests/MySQLMigratorTest.java`

**Interfaces:**
- Consumes: `Migrator`, `TestDatabases.mysql()`, `PostgreSQLMigratorTest.race` (reuse the static helper).
- Produces: verified MySQL behavior — DELIMITER procedures, backticks, backslash escapes, hash comments, GET_LOCK concurrency, version row absent after failure.

- [ ] **Step 1: Write the tests**

`src/test/java/org/lattejava/database/tests/MySQLMigratorTest.java`:

```java
package org.lattejava.database.tests;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import org.lattejava.database.migration.MigrationException;
import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.AfterMethod;
import org.testng.annotations.BeforeMethod;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class MySQLMigratorTest {
  private Connection connection;

  @BeforeMethod
  public void connectAndClean() throws Exception {
    connection = TestDatabases.mysql();
    try (Statement statement = connection.createStatement()) {
      statement.execute("DROP TABLE IF EXISTS versions");
      statement.execute("DROP TABLE IF EXISTS my_data");
      statement.execute("DROP TABLE IF EXISTS race_data");
      statement.execute("DROP TABLE IF EXISTS part_a");
      statement.execute("DROP TABLE IF EXISTS `odd;name`");
      statement.execute("DROP PROCEDURE IF EXISTS my_add_row");
    }
  }

  @AfterMethod(alwaysRun = true)
  public void close() throws Exception {
    if (connection != null) {
      connection.close();
    }
  }

  @Test
  public void fullFlowWithMySQLSyntax() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        # hash comment; with a semicolon
        -- dash comment; too
        CREATE TABLE my_data (id INT PRIMARY KEY, val TEXT);
        CREATE TABLE `odd;name` (id INT PRIMARY KEY);
        INSERT INTO my_data VALUES (1, 'it''s; got \\'backslash\\' escapes');
        DELIMITER $$
        CREATE PROCEDURE my_add_row()
        BEGIN
          INSERT INTO my_data VALUES (2, 'inserted; by the procedure');
        END$$
        DELIMITER ;
        CALL my_add_row()""");

    List<Version> applied = new Migrator(connection, dir).migrate();
    assertEquals(applied, List.of(Version.parse("1.0.0")));
    assertEquals(rows(connection, "SELECT val FROM my_data ORDER BY id"), List.of(
        List.of("it's; got 'backslash' escapes"),
        List.of("inserted; by the procedure")));
  }

  @Test
  public void failedMigrationRecordsNoVersionRow() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        CREATE TABLE part_a (id INT PRIMARY KEY);
        INSERT INTO does_not_exist VALUES (1);
        """);

    expectThrows(MigrationException.class, () -> new Migrator(connection, dir).migrate());
    // MySQL DDL implicitly commits, so part_a survives - documented partial-application behavior.
    // The version row must be absent either way, so a fixed script re-runs this migration.
    assertEquals(rows(connection, "SELECT version FROM versions"), List.of());
    assertEquals(rows(connection,
        "SELECT table_name FROM information_schema.tables WHERE table_schema = DATABASE() AND table_name = 'part_a'").size(), 1);
  }

  @Test
  public void concurrentMigratorsApplyExactlyOnce() throws Exception {
    Path dir = tempDir();
    write(dir, "1.0.0.sql", """
        CREATE TABLE race_data (id INT PRIMARY KEY);
        SELECT SLEEP(2);
        """);
    write(dir, "1.1.0.sql", "INSERT INTO race_data VALUES (1);");

    List<List<Version>> results = PostgreSQLMigratorTest.race(
        () -> { try (Connection c = TestDatabases.mysql()) { return new Migrator(c, dir).migrate(); } },
        () -> { try (Connection c = TestDatabases.mysql()) { return new Migrator(c, dir).migrate(); } });

    List<Version> all = List.of(Version.parse("1.0.0"), Version.parse("1.1.0"));
    assertTrue((results.get(0).equals(all) && results.get(1).isEmpty())
        || (results.get(1).equals(all) && results.get(0).isEmpty()), results.toString());
    assertEquals(rows(connection, "SELECT version FROM versions").size(), 2);
    assertEquals(rows(connection, "SELECT id FROM race_data"), List.of(List.of("1")));
  }
}
```

- [ ] **Step 2: Start MySQL and run the tests**

```bash
docker start migration-test-mysql 2>/dev/null || docker run -d --name migration-test-mysql -e MYSQL_ROOT_PASSWORD=mysql -e MYSQL_DATABASE=migration_test -p 3306:3306 mysql:9
latte test
```

Expected: PASS (MySQL can take ~20s to accept connections after first start — retry once if the first run skips).

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Add MySQL integration tests: DELIMITER procedures, escapes, GET_LOCK concurrency"
```

---

### Task 12: README and final verification

**Files:**
- Modify: `README.md`

**Interfaces:**
- Consumes: the finished library.
- Produces: user-facing documentation and a fully verified build.

- [ ] **Step 1: Write the README**

Replace `README.md` with:

````markdown
# database

Database utilities for latte-java. Currently: a zero-dependency SQL migration runner.

## Migrations

`Migrator` applies `*.sql` scripts in SemVer order and records each applied version — with
the script's SHA-256 checksum and the time it ran — in a version table (default `versions`).

```java
try (Connection connection = dataSource.getConnection()) {
  // From a directory
  List<Version> applied = new Migrator(connection, Path.of("db/migrations")).migrate();

  // Or from the classpath, with a custom version table name
  new Migrator(connection, "db/migrations", "schema_versions").migrate();
}
```

Migration files are named `<semver>.sql` (for example `1.36.3.sql` or `2.0.0-beta.1.sql`).
Build metadata (`1.0.0+build`) is not allowed. Files are read as UTF-8 and checksummed over
their raw bytes — editing an already-applied migration (even reformatting it) fails the next
run with `ChecksumException`. New migrations must be higher than the highest applied version;
out-of-order versions fail with `MigrationException`.

Concurrent JVMs are safe: the runner holds a session advisory lock (`pg_advisory_lock` on
PostgreSQL, `GET_LOCK` on MySQL/MariaDB) for the whole run. On other databases (H2, HSQLDB, …)
protection is best-effort via `SELECT ... FOR UPDATE` plus the version table's primary key.

Each migration runs in its own transaction and the version row commits with it. On PostgreSQL
a failed migration rolls back completely (transactional DDL). On MySQL/MariaDB, DDL commits
implicitly, so a failed migration can leave partial schema changes — the version row is not
recorded, so the fixed script re-runs from that migration.

Scripts are split into statements with a dialect-aware parser: comments (`--`, `/* */`, `#`
on MySQL), quoted strings/identifiers, PostgreSQL dollar-quoting (`$tag$ ... $tag$`) and
`E''` strings, MySQL backticks and client-style `DELIMITER` directives for stored procedures.

## Building

```bash
latte build   # compile + jar
latte test    # unit + integration tests
```

Integration tests run against H2 in memory, plus PostgreSQL and MySQL when reachable on
localhost (skipped otherwise):

```bash
docker run -d --name migration-test-pg -e POSTGRES_PASSWORD=postgres -e POSTGRES_DB=migration_test -p 5432:5432 postgres:17
docker run -d --name migration-test-mysql -e MYSQL_ROOT_PASSWORD=mysql -e MYSQL_DATABASE=migration_test -p 3306:3306 mysql:9
```

Connection defaults can be overridden with `MIGRATION_TEST_PG_URL` / `MIGRATION_TEST_PG_USER` /
`MIGRATION_TEST_PG_PASSWORD` and the `MIGRATION_TEST_MYSQL_*` equivalents.
````

- [ ] **Step 2: Full verification with both databases up**

```bash
docker start migration-test-pg migration-test-mysql
latte clean && latte test
```

Expected: BUILD SUCCESSFUL, zero failures, zero skips (PG and MySQL tests actually ran, not skipped — check the TestNG summary).

- [ ] **Step 3: Commit**

```bash
git add -A
git commit -m "Document the migration runner in the README"
```
