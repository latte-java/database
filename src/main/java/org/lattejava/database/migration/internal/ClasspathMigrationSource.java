package org.lattejava.database.migration.internal;

import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URISyntaxException;
import java.net.URL;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

import org.lattejava.database.migration.*;

public final class ClasspathMigrationSource implements MigrationSource {
  private final String location;

  public ClasspathMigrationSource(String location) {
    String normalized = location.strip();
    while (normalized.startsWith("/")) {
      normalized = normalized.substring(1);
    }
    while (normalized.endsWith("/")) {
      normalized = normalized.substring(0, normalized.length() - 1);
    }
    this.location = normalized;
  }

  @Override
  public List<Migration> load() throws MigrationException {
    ClassLoader classLoader = Thread.currentThread().getContextClassLoader();
    if (classLoader == null) {
      classLoader = ClasspathMigrationSource.class.getClassLoader();
    }

    List<Migration> migrations = new ArrayList<>();
    boolean found = false;
    try {
      Enumeration<URL> urls = classLoader.getResources(location);
      while (urls.hasMoreElements()) {
        URL url = urls.nextElement();
        found = true;
        switch (url.getProtocol()) {
          case "file" -> MigrationSource.loadDirectory(Path.of(url.toURI()), migrations);
          case "jar" -> loadFromJar(url, migrations);
          default -> throw new MigrationException(
              "Classpath location [" + location + "] resolved to unsupported URL [" + url + "]");
        }
      }
    } catch (IOException | URISyntaxException e) {
      throw new MigrationException("Unable to read migrations from classpath location [" + location + "]", e);
    }

    if (!found) {
      throw new MigrationException("Classpath location [" + location + "] does not exist");
    }
    return migrations;
  }

  private void loadFromJar(URL url, List<Migration> into) throws IOException, MigrationException {
    JarURLConnection connection = (JarURLConnection) url.openConnection();
    connection.setUseCaches(false);
    String prefix = location + "/";
    try (JarFile jar = connection.getJarFile()) {
      Enumeration<JarEntry> entries = jar.entries();
      while (entries.hasMoreElements()) {
        JarEntry entry = entries.nextElement();
        String name = entry.getName();
        if (entry.isDirectory() || !name.startsWith(prefix)) {
          continue;
        }
        String fileName = name.substring(prefix.length());
        if (fileName.contains("/") || !fileName.endsWith(".sql")) {
          continue;
        }
        try (InputStream in = jar.getInputStream(entry)) {
          into.add(MigrationSource.toMigration(fileName, in.readAllBytes()));
        }
      }
    }
  }
}
