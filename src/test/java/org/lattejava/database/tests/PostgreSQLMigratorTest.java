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
