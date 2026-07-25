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
        INSERT INTO `odd;name` VALUES (7);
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
    assertEquals(rows(connection, "SELECT id FROM `odd;name`"), List.of(List.of("7")));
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
