package org.lattejava.database.tests;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import org.lattejava.database.migration.ChecksumException;
import org.lattejava.database.migration.MigrationException;
import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.sha256;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertThrows;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;
import static org.testng.Assert.fail;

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
}
