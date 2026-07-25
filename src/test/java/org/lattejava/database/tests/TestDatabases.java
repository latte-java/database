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
