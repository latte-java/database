package org.lattejava.database.migration.internal;

public record SQLStatement(String sql, int index, int line) {
}
