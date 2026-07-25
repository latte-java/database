package org.lattejava.database.migration.internal;

import java.nio.*;
import java.nio.charset.*;
import java.security.*;
import java.sql.*;

public final class PostgreSQLDialect extends Dialect {
  // First 8 bytes of SHA-256 of the table name, as the advisory lock's 64-bit key
  static long lockKey(String table) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(table.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.wrap(hash).getLong();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a mandatory JDK algorithm", e);
    }
  }

  @Override
  public boolean dollarQuoting() {
    return true;
  }

  @Override
  public boolean eStrings() {
    return true;
  }

  @Override
  public void lock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_lock(?)", table);
  }

  @Override
  public boolean nestedBlockComments() {
    return true;
  }

  @Override
  public void unlock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_unlock(?)", table);
  }

  private void execute(Connection connection, String sql, String table) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, lockKey(table));
      statement.executeQuery().close();
    }
  }
}
