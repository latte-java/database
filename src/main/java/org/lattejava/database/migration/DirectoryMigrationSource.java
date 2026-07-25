package org.lattejava.database.migration;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

final class DirectoryMigrationSource implements MigrationSource {
  private final Path directory;

  DirectoryMigrationSource(Path directory) {
    this.directory = directory;
  }

  @Override
  public List<Migration> load() throws MigrationException {
    List<Migration> migrations = new ArrayList<>();
    MigrationSource.loadDirectory(directory, migrations);
    return migrations;
  }
}
