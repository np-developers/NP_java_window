package com.npjava.core.project;

import java.util.ArrayList;
import java.util.List;

/**
 * Minimal lexical pass over Java source. It does not parse Java; it only tells code apart from comments, string/char
 * literals and text blocks so that brace counting and declaration scanning are not fooled by them.
 */
public final class JavaLexical {

    /** Lexical state at the start of a line. */
    public enum State { CODE, BLOCK_COMMENT, TEXT_BLOCK }

    /**
     * @param blanked same length as the input: comment text and literal contents are replaced by spaces (line breaks
     *                kept; the quote characters of literals are kept).
     * @param lineStart lexical state at the beginning of each line (index 0 = first line)
     */
    public record Result(String blanked, List<State> lineStart) {}

    private enum S { CODE, LINE_COMMENT, BLOCK_COMMENT, STRING, CHAR, TEXT_BLOCK }

    private JavaLexical() {}

    public static String blank(String src) {
        return analyze(src).blanked();
    }

    public static Result analyze(String src) {
        char[] c = src.toCharArray();
        int n = c.length;
        List<State> lineStart = new ArrayList<>();
        lineStart.add(State.CODE);
        S s = S.CODE;
        int i = 0;
        while (i < n) {
            char ch = c[i];
            switch (s) {
                case CODE -> {
                    if (ch == '/' && i + 1 < n && c[i + 1] == '/') {
                        c[i] = ' ';
                        c[i + 1] = ' ';
                        i += 2;
                        s = S.LINE_COMMENT;
                    } else if (ch == '/' && i + 1 < n && c[i + 1] == '*') {
                        c[i] = ' ';
                        c[i + 1] = ' ';
                        i += 2;
                        s = S.BLOCK_COMMENT;
                    } else if (ch == '"') {
                        if (i + 2 < n && c[i + 1] == '"' && c[i + 2] == '"') {
                            i += 3;
                            s = S.TEXT_BLOCK;
                        } else {
                            i++;
                            s = S.STRING;
                        }
                    } else if (ch == '\'') {
                        i++;
                        s = S.CHAR;
                    } else {
                        if (ch == '\n') {
                            lineStart.add(State.CODE);
                        }
                        i++;
                    }
                }
                case LINE_COMMENT -> {
                    if (ch == '\n') {
                        s = S.CODE;
                        lineStart.add(State.CODE);
                    } else if (ch != '\r') {
                        c[i] = ' ';
                    }
                    i++;
                }
                case BLOCK_COMMENT -> {
                    if (ch == '*' && i + 1 < n && c[i + 1] == '/') {
                        c[i] = ' ';
                        c[i + 1] = ' ';
                        i += 2;
                        s = S.CODE;
                    } else {
                        if (ch == '\n') {
                            lineStart.add(State.BLOCK_COMMENT);
                        } else if (ch != '\r') {
                            c[i] = ' ';
                        }
                        i++;
                    }
                }
                case STRING, CHAR -> {
                    char quote = s == S.STRING ? '"' : '\'';
                    if (ch == '\\' && i + 1 < n && c[i + 1] != '\n' && c[i + 1] != '\r') {
                        c[i] = ' ';
                        c[i + 1] = ' ';
                        i += 2;
                    } else if (ch == quote) {
                        i++;
                        s = S.CODE;
                    } else if (ch == '\n') {
                        // unterminated literal: recover at end of line
                        s = S.CODE;
                        lineStart.add(State.CODE);
                        i++;
                    } else {
                        if (ch != '\r') {
                            c[i] = ' ';
                        }
                        i++;
                    }
                }
                case TEXT_BLOCK -> {
                    if (ch == '\\' && i + 1 < n && c[i + 1] != '\n' && c[i + 1] != '\r') {
                        c[i] = ' ';
                        c[i + 1] = ' ';
                        i += 2;
                    } else if (ch == '"' && i + 2 < n && c[i + 1] == '"' && c[i + 2] == '"') {
                        i += 3;
                        s = S.CODE;
                    } else {
                        if (ch == '\n') {
                            lineStart.add(State.TEXT_BLOCK);
                        } else if (ch != '\r') {
                            c[i] = ' ';
                        }
                        i++;
                    }
                }
            }
        }
        return new Result(new String(c), lineStart);
    }
}
