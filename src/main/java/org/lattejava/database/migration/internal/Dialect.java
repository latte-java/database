package org.lattejava.database.migration.internal;

import java.sql.*;
import java.util.*;

import org.lattejava.database.migration.*;

public abstract class Dialect {
  public static Dialect detect(DatabaseMetaData metaData) throws SQLException {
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

  public boolean backslashEscapes() {
    return false;
  }

  public boolean backticks() {
    return false;
  }

  public boolean delimiterDirective() {
    return false;
  }

  public boolean dollarQuoting() {
    return false;
  }

  public boolean eStrings() {
    return false;
  }

  public boolean hashComments() {
    return false;
  }

  /**
   * Acquires the cross-JVM migration lock. Called before the version table is created, so implementations must not
   * depend on any table existing. Waits indefinitely.
   */
  public abstract void lock(Connection connection, String table) throws SQLException, MigrationException;

  public boolean nestedBlockComments() {
    return false;
  }

  /**
   * True when there is no session-scoped lock and each migration must re-check under FOR UPDATE.
   */
  public boolean perMigrationGuard() {
    return false;
  }

  public abstract void unlock(Connection connection, String table) throws SQLException;
}
