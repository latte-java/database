package org.lattejava.database.migration;

import java.util.ArrayList;
import java.util.List;

final class SQLScriptParser {
  private SQLScriptParser() {
  }

  static List<SQLStatement> parse(String script, Dialect dialect) {
    List<SQLStatement> statements = new ArrayList<>();
    StringBuilder current = new StringBuilder();
    String delimiter = ";";
    boolean meaningful = false; // current fragment has non-comment, non-whitespace content
    boolean lineStart = true;   // nothing but whitespace seen on the current source line
    int line = 1;
    int statementLine = 1;
    int index = 0;
    int i = 0;
    int n = script.length();

    while (i < n) {
      char c = script.charAt(i);

      // MySQL client-side DELIMITER directive (line start, between statements, never sent)
      if (dialect.delimiterDirective() && lineStart && !meaningful && isDelimiterDirective(script, i)) {
        int eol = indexOrEnd(script, i);
        String token = script.substring(i + "DELIMITER".length(), eol).trim();
        delimiter = token.isEmpty() ? ";" : token;
        current.setLength(0);
        i = eol;
        continue;
      }

      // Statement terminator (";" or the active DELIMITER token)
      if (script.startsWith(delimiter, i)) {
        if (meaningful) {
          statements.add(new SQLStatement(current.toString().trim(), index++, statementLine));
        }
        current.setLength(0);
        meaningful = false;
        lineStart = false;
        i += delimiter.length();
        continue;
      }

      // Line comments: -- everywhere, # on MySQL
      if ((c == '-' && next(script, i) == '-') || (c == '#' && dialect.hashComments())) {
        int eol = indexOrEnd(script, i);
        current.append(script, i, eol);
        i = eol;
        continue;
      }

      // Block comments, nested on PostgreSQL
      if (c == '/' && next(script, i) == '*') {
        int j = i + 2;
        int depth = 1;
        while (j < n && depth > 0) {
          char d = script.charAt(j);
          if (d == '\n') {
            line++;
          } else if (d == '/' && next(script, j) == '*' && dialect.nestedBlockComments()) {
            depth++;
            j++;
          } else if (d == '*' && next(script, j) == '/') {
            depth--;
            j++;
          }
          j++;
        }
        current.append(script, i, j);
        i = j;
        continue;
      }

      // Dollar-quoted strings (PostgreSQL): $$...$$ or $tag$...$tag$
      if (c == '$' && dialect.dollarQuoting()) {
        int tagEnd = dollarTagEnd(script, i);
        if (tagEnd != -1) {
          String tag = script.substring(i, tagEnd + 1);
          int close = script.indexOf(tag, tagEnd + 1);
          int end = close == -1 ? n : close + tag.length();
          if (!meaningful) {
            meaningful = true;
            statementLine = line;
          }
          line += countLines(script, i, end);
          current.append(script, i, end);
          lineStart = false;
          i = end;
          continue;
        }
        // Not a dollar quote (e.g. a lone $) — fall through to the plain-character case
      }

      // Quoted strings and identifiers: '...', "...", and `...` on MySQL
      if (c == '\'' || c == '"' || (c == '`' && dialect.backticks())) {
        boolean backslashes = (c != '`' && dialect.backslashEscapes())
            || (c == '\'' && dialect.eStrings() && isEStringPrefix(current));
        int j = i + 1;
        while (j < n) {
          char d = script.charAt(j);
          if (d == '\\' && backslashes) {
            j += 2; // skip the escaped character
          } else if (d == c && next(script, j) == c) {
            j += 2; // doubled quote ('' "" ``)
          } else if (d == c) {
            j++;
            break;
          } else {
            j++;
          }
        }
        int end = Math.min(j, n);
        if (!meaningful) {
          meaningful = true;
          statementLine = line;
        }
        line += countLines(script, i, end);
        current.append(script, i, end);
        lineStart = false;
        i = end;
        continue;
      }

      // Plain character
      if (c == '\n') {
        line++;
        lineStart = true;
      } else if (!Character.isWhitespace(c)) {
        if (!meaningful) {
          meaningful = true;
          statementLine = line;
        }
        lineStart = false;
      }
      current.append(c);
      i++;
    }

    if (meaningful) {
      statements.add(new SQLStatement(current.toString().trim(), index, statementLine));
    }
    return statements;
  }

  private static char next(String s, int i) {
    return i + 1 < s.length() ? s.charAt(i + 1) : '\0';
  }

  private static int indexOrEnd(String s, int from) {
    int i = s.indexOf('\n', from);
    return i == -1 ? s.length() : i;
  }

  private static int countLines(String s, int from, int to) {
    int count = 0;
    for (int i = from; i < to; i++) {
      if (s.charAt(i) == '\n') {
        count++;
      }
    }
    return count;
  }

  private static boolean isDelimiterDirective(String script, int i) {
    int after = i + "DELIMITER".length();
    return script.regionMatches(true, i, "DELIMITER", 0, "DELIMITER".length())
        && after < script.length()
        && (script.charAt(after) == ' ' || script.charAt(after) == '\t');
  }

  // Returns the index of the closing $ of the opening tag ($$ or $tag$), or -1 if not a dollar quote
  private static int dollarTagEnd(String script, int start) {
    int n = script.length();
    int j = start + 1;
    if (j < n && script.charAt(j) == '$') {
      return j;
    }
    if (j < n && (Character.isLetter(script.charAt(j)) || script.charAt(j) == '_')) {
      j++;
      while (j < n && (Character.isLetterOrDigit(script.charAt(j)) || script.charAt(j) == '_')) {
        j++;
      }
      if (j < n && script.charAt(j) == '$') {
        return j;
      }
    }
    return -1;
  }

  // True when the character before a ' is a standalone E/e (PostgreSQL escape-string prefix)
  private static boolean isEStringPrefix(StringBuilder current) {
    int length = current.length();
    if (length == 0 || (current.charAt(length - 1) != 'E' && current.charAt(length - 1) != 'e')) {
      return false;
    }
    if (length == 1) {
      return true;
    }
    char before = current.charAt(length - 2);
    return !Character.isLetterOrDigit(before) && before != '_' && before != '"';
  }
}
