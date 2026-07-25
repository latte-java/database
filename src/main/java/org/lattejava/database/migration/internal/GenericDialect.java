package org.lattejava.database.migration.internal;

import java.sql.*;

/**
 * H2, HSQLDB, and unknown databases. There is no session-scoped lock, so mutual exclusion is best-effort: each
 * migration's transaction re-checks the version table under {@code SELECT ... FOR UPDATE}, and the primary key on
 * {@code version} is the hard backstop.
 */
public final class GenericDialect extends Dialect {
  @Override
  public void lock(Connection connection, String table) {
    // No session-scoped lock available
  }

  @Override
  public boolean perMigrationGuard() {
    return true;
  }

  @Override
  public void unlock(Connection connection, String table) {
    // Nothing to release
  }
}
