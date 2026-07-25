package org.lattejava.database.migration.internal;

import org.lattejava.database.migration.*;

/**
 * A single migration script.
 *
 * @param version  the version parsed from the file name (e.g. {@code 1.36.3.sql})
 * @param contents the script decoded as UTF-8
 * @param checksum lowercase hex SHA-256 of the file's raw bytes
 */
public record Migration(Version version, String contents, String checksum) {
}
