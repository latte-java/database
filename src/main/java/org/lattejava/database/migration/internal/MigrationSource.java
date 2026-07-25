package org.lattejava.database.migration.internal;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Stream;

import org.lattejava.database.migration.*;

public interface MigrationSource {
  List<Migration> load() throws MigrationException;

  static Migration toMigration(String fileName, byte[] bytes) throws MigrationException {
    String base = fileName.substring(0, fileName.length() - ".sql".length());
    Version version;
    try {
      version = Version.parse(base);
    } catch (IllegalArgumentException e) {
      throw new MigrationException(
          "Migration file [" + fileName + "] is not named <semver>.sql: " + e.getMessage(), e);
    }
    return new Migration(version, new String(bytes, StandardCharsets.UTF_8), sha256Hex(bytes));
  }

  static void loadDirectory(Path directory, List<Migration> into) throws MigrationException {
    if (!Files.isDirectory(directory)) {
      throw new MigrationException("Migration directory [" + directory + "] does not exist");
    }

    try (Stream<Path> files = Files.list(directory)) {
      for (Path path : files.filter(Files::isRegularFile).sorted().toList()) {
        String name = path.getFileName().toString();
        if (name.endsWith(".sql")) {
          into.add(toMigration(name, Files.readAllBytes(path)));
        }
      }
    } catch (IOException e) {
      throw new MigrationException("Unable to read migrations from [" + directory + "]", e);
    }
  }

  static String sha256Hex(byte[] bytes) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is a mandatory JDK algorithm", e);
    }
  }
}
