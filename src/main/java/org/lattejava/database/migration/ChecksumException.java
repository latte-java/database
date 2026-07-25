package org.lattejava.database.migration;

/**
 * Thrown when a previously applied migration no longer matches the recorded SHA-256 checksum,
 * or when the file for a recorded version no longer exists. The message lists every mismatch.
 */
public class ChecksumException extends MigrationException {
  public ChecksumException(String message) {
    super(message);
  }
}
