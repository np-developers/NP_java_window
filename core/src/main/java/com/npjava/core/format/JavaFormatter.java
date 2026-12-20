package com.npjava.core.format;

import com.npjava.core.project.JavaLexical;
import com.npjava.core.project.JavaLexical.State;

import java.util.ArrayList;
import java.util.List;

/**
 * Brace-based re-indenter (4 spaces). Port of the Android app's "Format" action with its bugs fixed: the Android
 * version rewrote spacing around every brace with regexes, which corrupted code such as {@code });} and braces inside
 * strings. This version changes only indentation, trailing whitespace and runs of blank lines, and leaves text blocks
 * untouched.
 */
public final class JavaFormatter {

    private static final String INDENT = "    ";

    private JavaFormatter() {}

    public static String format(String source) {
        String eol = source.contains("\r\n") ? "\r\n" : "\n";
        JavaLexical.Result lex = JavaLexical.analyze(source);
        String[] lines = source.split("\\R", -1);
        String[] blanked = lex.blanked().split("\\R", -1);

        List<String> out = new ArrayList<>();
        int depth = 0;
        boolean lastBlank = false;
        for (int i = 0; i < lines.length; i++) {
            String line = lines[i];
            State state = i < lex.lineStart().size() ? lex.lineStart().get(i) : State.CODE;
            if (state == State.TEXT_BLOCK) {
                out.add(line);
                lastBlank = false;
                continue;
            }
            String trimmed = line.strip();
            if (trimmed.isEmpty()) {
                if (!lastBlank && !out.isEmpty()) {
                    out.add("");
                    lastBlank = true;
                }
                continue;
            }
            lastBlank = false;
            String code = blanked[i].strip();
            if (state == State.BLOCK_COMMENT) {
                out.add(INDENT.repeat(depth) + (trimmed.startsWith("*") ? " " : "") + trimmed);
                continue;
            }
            int leadingClosers = 0;
            while (leadingClosers < code.length() && code.charAt(leadingClosers) == '}') {
                leadingClosers++;
            }
            int opens = 0;
            int closes = 0;
            for (int k = 0; k < code.length(); k++) {
                char c = code.charAt(k);
                if (c == '{') {
                    opens++;
                } else if (c == '}') {
                    closes++;
                }
            }
            out.add(INDENT.repeat(Math.max(0, depth - leadingClosers)) + trimmed);
            depth = Math.max(0, depth + opens - closes);
        }
        while (!out.isEmpty() && out.get(out.size() - 1).isEmpty()) {
            out.remove(out.size() - 1);
        }
        return String.join(eol, out) + (out.isEmpty() ? "" : eol);
    }
}
