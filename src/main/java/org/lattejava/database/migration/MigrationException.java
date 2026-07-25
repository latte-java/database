package org.lattejava.database.migration;

/**
 * Thrown when a migration run fails: the version table cannot be created, a migration file is
 * misnamed, versions are duplicated or out of order, a lock cannot be acquired, or a SQL
 * statement fails while a migration is being applied.
 */
public class MigrationException extends Exception {
  public MigrationException(String message) {
    super(message);
  }

  public MigrationException(String message, Throwable cause) {
    super(message, cause);
  }
}
