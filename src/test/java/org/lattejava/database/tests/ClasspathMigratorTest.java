package org.lattejava.database.tests;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;

import org.lattejava.database.migration.MigrationException;
import org.lattejava.database.migration.Migrator;
import org.lattejava.database.migration.Version;
import org.testng.annotations.Test;

import static org.lattejava.database.tests.MigratorTestSupport.rows;
import static org.lattejava.database.tests.MigratorTestSupport.tempDir;
import static org.lattejava.database.tests.MigratorTestSupport.write;
import static org.testng.Assert.assertEquals;
import static org.testng.Assert.assertTrue;
import static org.testng.Assert.expectThrows;

public class ClasspathMigratorTest {
  @Test
  public void loadsFromExplodedClasspathDirectory() throws Exception {
    Path root = tempDir();
    Path migrations = Files.createDirectories(root.resolve("db/migration"));
    write(migrations, "1.0.0.sql", "CREATE TABLE cp_data (id INT PRIMARY KEY);");
    write(migrations, "1.1.0.sql", "INSERT INTO cp_data VALUES (1);");

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = withClassLoader(new URL[]{root.toUri().toURL()},
          () -> new Migrator(connection, "db/migration").migrate());
      assertEquals(applied, List.of(Version.parse("1.0.0"), Version.parse("1.1.0")));
      assertEquals(rows(connection, "SELECT id FROM cp_data"), List.of(List.of("1")));
    }
  }

  @Test
  public void loadsFromJar() throws Exception {
    Path jar = tempDir().resolve("migrations.jar");
    try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(jar))) {
      // Directory entries are required for the classloader to resolve the location URL
      out.putNextEntry(new JarEntry("db/"));
      out.closeEntry();
      out.putNextEntry(new JarEntry("db/migration/"));
      out.closeEntry();
      addEntry(out, "db/migration/1.0.0.sql", "CREATE TABLE jar_data (id INT PRIMARY KEY);");
      addEntry(out, "db/migration/1.1.0.sql", "INSERT INTO jar_data VALUES (1);");
    }

    try (Connection connection = TestDatabases.h2()) {
      List<Version> applied = withClassLoader(new URL[]{jar.toUri().toURL()},
          () -> new Migrator(connection, "db/migration").migrate());
      assertEquals(applied, List.of(Version.parse("1.0.0"), Version.parse("1.1.0")));
      assertEquals(rows(connection, "SELECT id FROM jar_data"), List.of(List.of("1")));
    }
  }

  @Test
  public void duplicateVersionsAcrossClasspathRootsFail() throws Exception {
    Path rootA = tempDir();
    Path rootB = tempDir();
    write(Files.createDirectories(rootA.resolve("db/migration")), "1.0.0.sql", "SELECT 1;");
    write(Files.createDirectories(rootB.resolve("db/migration")), "1.0.0.sql", "SELECT 2;");

    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class,
          () -> withClassLoader(new URL[]{rootA.toUri().toURL(), rootB.toUri().toURL()},
              () -> new Migrator(connection, "db/migration").migrate()));
      assertTrue(e.getMessage().contains("same version"), e.getMessage());
    }
  }

  @Test
  public void missingClasspathLocationFails() throws Exception {
    try (Connection connection = TestDatabases.h2()) {
      MigrationException e = expectThrows(MigrationException.class,
          () -> new Migrator(connection, "no/such/location").migrate());
      assertTrue(e.getMessage().contains("no/such/location"), e.getMessage());
    }
  }

  private static void addEntry(JarOutputStream out, String name, String contents) throws Exception {
    out.putNextEntry(new JarEntry(name));
    out.write(contents.getBytes());
    out.closeEntry();
  }

  private interface MigrateCall {
    List<Version> run() throws MigrationException;
  }

  private static List<Version> withClassLoader(URL[] urls, MigrateCall call) throws MigrationException {
    Thread thread = Thread.currentThread();
    ClassLoader original = thread.getContextClassLoader();
    // Parent null: only the given roots are visible, keeping the test hermetic
    try (URLClassLoader loader = new URLClassLoader(urls, null)) {
      thread.setContextClassLoader(loader);
      return call.run();
    } catch (java.io.IOException e) {
      throw new RuntimeException(e);
    } finally {
      thread.setContextClassLoader(original);
    }
  }
}
