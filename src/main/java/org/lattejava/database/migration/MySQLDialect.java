package org.lattejava.database.migration;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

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
