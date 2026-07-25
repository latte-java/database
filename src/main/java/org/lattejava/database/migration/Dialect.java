package org.lattejava.database.migration;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.SQLException;
import java.util.Locale;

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
