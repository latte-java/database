package org.lattejava.database.tests;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

public final class MigratorTestSupport {
  private MigratorTestSupport() {
  }

  public static Path tempDir() throws IOException {
    return Files.createTempDirectory("migrations");
  }

  public static void write(Path dir, String name, String contents) throws IOException {
    Files.writeString(dir.resolve(name), contents);
  }

  public static String sha256(Path file) throws IOException, NoSuchAlgorithmException {
    return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
  }

  /** Runs a query and returns every row as a list of column string values. */
  public static List<List<String>> rows(Connection connection, String sql) throws SQLException {
    List<List<String>> results = new ArrayList<>();
    try (Statement statement = connection.createStatement();
         ResultSet resultSet = statement.executeQuery(sql)) {
      int columns = resultSet.getMetaData().getColumnCount();
      while (resultSet.next()) {
        List<String> row = new ArrayList<>();
        for (int i = 1; i <= columns; i++) {
          row.add(resultSet.getString(i));
        }
        results.add(row);
      }
    }
    return results;
  }
}
