package org.lattejava.database.migration;

import java.nio.file.*;
import java.sql.*;
import java.time.*;
import java.util.*;

import org.lattejava.database.migration.internal.*;

/**
 * Applies SQL migration scripts in SemVer order and records each applied version in a version table (default name
 * {@code versions}) together with the script's SHA-256 checksum and the time it was applied (epoch milliseconds UTC).
 *
 * <p>Migrations are files named {@code <semver>.sql} (e.g. {@code 1.36.3.sql}) loaded from a
 * directory or a classpath location. Previously applied migrations are verified against their recorded checksums before
 * anything runs; a mismatch raises {@link ChecksumException}. Concurrent JVMs are serialized with a session advisory
 * lock on PostgreSQL and MySQL/MariaDB, and best-effort {@code SELECT ... FOR UPDATE} plus the primary key elsewhere.
 *
 * <p>The caller owns the {@link Connection}: it is never closed, and its original autoCommit
 * state is restored before this class returns or throws.
 */
public class Migrator {
  public static final String CREATE_VERSION_TABLE = """
      CREATE TABLE %s (
          version VARCHAR(255) NOT NULL PRIMARY KEY,
          checksum CHAR(64) NOT NULL,
          installed_instant BIGINT NOT NULL
      )
      """;
  public static final String INSERT_INTO_VERSION = "INSERT INTO %s (version, checksum, installed_instant) VALUES (?, ?, ?)";
  public static final String SELECT_FROM_VERSION = "SELECT version, checksum FROM %s";
  public static final String SELECT_FROM_VERSION_FOR_UPDATE = "SELECT version FROM %s FOR UPDATE";

  private final Connection connection;
  private final MigrationSource source;
  private final String table;

  /**
   * Migrates from a directory, recording versions in the {@code versions} table.
   */
  public Migrator(Connection connection, Path directory) {
    this(connection, new DirectoryMigrationSource(directory), "versions");
  }

  /**
   * Migrates from a directory, recording versions in the named table.
   */
  public Migrator(Connection connection, Path directory, String table) {
    this(connection, new DirectoryMigrationSource(directory), table);
  }

  /**
   * Migrates from a classpath location (e.g. {@code db/migrations}).
   */
  public Migrator(Connection connection, String classpathLocation) {
    this(connection, new ClasspathMigrationSource(classpathLocation), "versions");
  }

  /**
   * Migrates from a classpath location, recording versions in the named table.
   */
  public Migrator(Connection connection, String classpathLocation, String table) {
    this(connection, new ClasspathMigrationSource(classpathLocation), table);
  }

  private Migrator(Connection connection, MigrationSource source, String table) {
    this.connection = Objects.requireNonNull(connection, "connection");
    this.source = source;
    this.table = Objects.requireNonNull(table, "table");
  }

  private static String firstLine(String sql) {
    int newline = sql.indexOf('\n');
    return newline == -1 ? sql : sql.substring(0, newline) + " ...";
  }

  /**
   * Runs the migration: verifies checksums of applied migrations, then applies each pending migration in its own
   * transaction.
   *
   * @return the versions applied by this run, in application order (empty when up to date)
   * @throws ChecksumException  if an applied migration's file is missing or was modified
   * @throws MigrationException if the run fails for any other reason
   */
  public List<Version> migrate() throws MigrationException {
    boolean originalAutoCommit;
    try {
      originalAutoCommit = connection.getAutoCommit();
      connection.setAutoCommit(true);
    } catch (SQLException e) {
      throw new MigrationException("Unable to inspect the database connection", e);
    }

    Dialect dialect;
    try {
      dialect = Dialect.detect(connection.getMetaData());
    } catch (SQLException e) {
      MigrationException failure = new MigrationException("Unable to inspect the database connection", e);
      try {
        connection.setAutoCommit(originalAutoCommit);
      } catch (SQLException restoreFailure) {
        failure.addSuppressed(restoreFailure);
      }
      throw failure;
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
      if (locked) {
        try {
          connection.setAutoCommit(true);
          dialect.unlock(connection, table);
        } catch (SQLException e) {
          if (failure == null) {
            failure = new MigrationException("Unable to release the migration lock", e);
          } else {
            failure.addSuppressed(e);
          }
        }
      }
      try {
        connection.setAutoCommit(originalAutoCommit);
      } catch (SQLException e) {
        if (failure == null) {
          failure = new MigrationException("Unable to restore the connection state", e);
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

  private boolean apply(Dialect dialect, Migration migration) throws SQLException, MigrationException {
    connection.setAutoCommit(false);
    try {
      if (dialect.perMigrationGuard() && guardFindsVersion(migration.version())) {
        connection.rollback();
        connection.setAutoCommit(true);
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

      try (PreparedStatement insert = connection.prepareStatement(INSERT_INTO_VERSION.formatted(table))) {
        insert.setString(1, migration.version().toString());
        insert.setString(2, migration.checksum());
        insert.setLong(3, Instant.now().toEpochMilli());
        insert.executeUpdate();
      }

      connection.commit();
      connection.setAutoCommit(true);
      return true;
    } catch (SQLException | MigrationException | RuntimeException | Error e) {
      rollbackAfterFailure(e);
      throw e;
    }
  }

  private void ensureTable() throws SQLException, MigrationException {
    if (tableExists()) {
      return;
    }

    try (Statement statement = connection.createStatement()) {
      statement.execute(CREATE_VERSION_TABLE.formatted(table));
    } catch (SQLException e) {
      // On dialects without an up-front lock, another JVM may have won the creation race
      if (!tableExists()) {
        throw new MigrationException("Unable to create the version table [" + table + "]", e);
      }
    }
  }

  private boolean guardFindsVersion(Version version) throws SQLException {
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(SELECT_FROM_VERSION_FOR_UPDATE.formatted(table))) {
      while (resultSet.next()) {
        if (version.toString().equals(resultSet.getString(1))) {
          return true;
        }
      }
    }
    return false;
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

  private Map<Version, String> loadRecordedVersions() throws SQLException, MigrationException {
    Map<Version, String> recorded = new HashMap<>();
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(SELECT_FROM_VERSION.formatted(table))) {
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

  /**
   * Rolls back the in-progress migration transaction and restores autoCommit after a failure, suppressing any secondary
   * failure onto {@code failure} rather than replacing it.
   */
  private void rollbackAfterFailure(Throwable failure) {
    try {
      connection.rollback();
    } catch (SQLException rollbackFailure) {
      failure.addSuppressed(rollbackFailure);
    }
    try {
      connection.setAutoCommit(true);
    } catch (SQLException r) {
      failure.addSuppressed(r);
    }
  }

  private boolean tableExists() throws SQLException {
    DatabaseMetaData metaData = connection.getMetaData();
    for (String candidate : new String[]{table, table.toUpperCase(Locale.ROOT), table.toLowerCase(Locale.ROOT)}) {
      try (ResultSet tables = metaData.getTables(null, null, candidate, new String[]{"TABLE"})) {
        if (tables.next()) {
          return true;
        }
      }
    }

    return false;
  }

  private void verifyChecksums(Map<Version, String> recorded, List<Migration> migrations)
      throws ChecksumException {
    Map<Version, Migration> byVersion = new HashMap<>();
    for (Migration migration : migrations) {
      byVersion.put(migration.version(), migration);
    }

    List<String> problems = new ArrayList<>();
    recorded.entrySet()
            .stream()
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
}
