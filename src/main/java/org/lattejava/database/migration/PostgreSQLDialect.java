package org.lattejava.database.migration;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

final class PostgreSQLDialect extends Dialect {
  @Override
  void lock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_lock(?)", table);
  }

  @Override
  void unlock(Connection connection, String table) throws SQLException {
    execute(connection, "SELECT pg_advisory_unlock(?)", table);
  }

  @Override
  boolean dollarQuoting() {
    return true;
  }

  @Override
  boolean eStrings() {
    return true;
  }

  @Override
  boolean nestedBlockComments() {
    return true;
  }

  private void execute(Connection connection, String sql, String table) throws SQLException {
    try (PreparedStatement statement = connection.prepareStatement(sql)) {
      statement.setLong(1, lockKey(table));
      statement.executeQuery().close();
    }
  }

  // First 8 bytes of SHA-256 of the table name, as the advisory lock's 64-bit key
  static long lockKey(String table) {
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256").digest(table.getBytes(StandardCharsets.UTF_8));
      return ByteBuffer.wrap(hash).getLong();
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a mandatory JDK algorithm", e);
    }
  }
}
