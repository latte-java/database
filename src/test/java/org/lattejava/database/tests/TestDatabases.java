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
    return DriverManager.getConnection("jdbc:h2:mem:database_test_" + counter.incrementAndGet() + ";DB_CLOSE_DELAY=-1", "sa", "");
  }

  static Connection postgresql() {
    return connect("PostgreSQL", "jdbc:postgresql://localhost:5432/database_test");
  }

  static Connection mysql() {
    return connect("MySQL", "jdbc:mysql://localhost:3306/database_test");
  }

  private static Connection connect(String name, String url) {
    try {
      return DriverManager.getConnection(url, "dev", "dev");
    } catch (SQLException e) {
      throw new SkipException(name + " is not reachable at [" + url + "] - start it locally or in Docker to run these tests (" + e.getMessage() + ")");
    }
  }
}
