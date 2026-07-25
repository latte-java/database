package org.lattejava.database.migration;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A strict SemVer 2.0.0 version. Build metadata ({@code +…}) is rejected because two
 * migration files could otherwise tie in precedence while being distinct files.
 *
 * @param major      the major version
 * @param minor      the minor version
 * @param patch      the patch version
 * @param preRelease the dot-separated pre-release identifiers, or null when absent
 */
public record Version(int major, int minor, int patch, String preRelease) implements Comparable<Version> {
  // The official semver.org regex, group 5 (build metadata) matched only to reject it
  private static final Pattern PATTERN = Pattern.compile(
      "^(0|[1-9]\\d*)\\.(0|[1-9]\\d*)\\.(0|[1-9]\\d*)"
      + "(?:-((?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*)(?:\\.(?:0|[1-9]\\d*|\\d*[a-zA-Z-][0-9a-zA-Z-]*))*))?"
      + "(?:\\+([0-9a-zA-Z-]+(?:\\.[0-9a-zA-Z-]+)*))?$");

  /**
   * Parses a strict SemVer string such as {@code 1.36.3} or {@code 2.0.0-beta.1}.
   *
   * @param value the version string
   * @return the parsed version
   * @throws IllegalArgumentException if the value is not valid SemVer or contains build metadata
   */
  public static Version parse(String value) {
    if (value == null) {
      throw new IllegalArgumentException("Version must not be null");
    }

    Matcher matcher = PATTERN.matcher(value);
    if (!matcher.matches()) {
      throw new IllegalArgumentException("Invalid SemVer version [" + value + "]");
    }
    if (matcher.group(5) != null) {
      throw new IllegalArgumentException("Build metadata is not allowed in migration versions [" + value + "]");
    }

    return new Version(Integer.parseInt(matcher.group(1)), Integer.parseInt(matcher.group(2)),
        Integer.parseInt(matcher.group(3)), matcher.group(4));
  }

  @Override
  public int compareTo(Version other) {
    int result = Integer.compare(major, other.major);
    if (result != 0) {
      return result;
    }
    result = Integer.compare(minor, other.minor);
    if (result != 0) {
      return result;
    }
    result = Integer.compare(patch, other.patch);
    if (result != 0) {
      return result;
    }

    // A pre-release version has lower precedence than the associated normal version
    if (preRelease == null) {
      return other.preRelease == null ? 0 : 1;
    }
    if (other.preRelease == null) {
      return -1;
    }

    String[] mine = preRelease.split("\\.");
    String[] theirs = other.preRelease.split("\\.");
    for (int i = 0; i < Math.min(mine.length, theirs.length); i++) {
      result = compareIdentifiers(mine[i], theirs[i]);
      if (result != 0) {
        return result;
      }
    }
    return Integer.compare(mine.length, theirs.length);
  }

  @Override
  public String toString() {
    return major + "." + minor + "." + patch + (preRelease == null ? "" : "-" + preRelease);
  }

  private static int compareIdentifiers(String a, String b) {
    boolean aNumeric = a.chars().allMatch(Character::isDigit);
    boolean bNumeric = b.chars().allMatch(Character::isDigit);
    if (aNumeric && bNumeric) {
      // No leading zeros (enforced by the pattern), so longer means larger
      int result = Integer.compare(a.length(), b.length());
      return result != 0 ? result : a.compareTo(b);
    }
    if (aNumeric != bNumeric) {
      return aNumeric ? -1 : 1; // numeric identifiers sort below alphanumeric ones
    }
    return a.compareTo(b); // ASCII sort order
  }
}
