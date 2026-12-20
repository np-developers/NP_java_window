package com.npjava.core.build;

import com.npjava.core.build.Diagnostic.Severity;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses the plain-text diagnostics printed by {@code javac}:
 * <pre>
 * C:\work\Main.java:5: error: ';' expected
 *         int x = 5
 *                  ^
 * </pre>
 */
public final class DiagnosticParser {

    private static final Pattern LOCATED = Pattern.compile("^(.+?):(\\d+): (error|warning): ?(.*)$");
    private static final Pattern GENERAL = Pattern.compile("^(error|warning): ?(.*)$");
    private static final Pattern NOTE = Pattern.compile("^Note: (.*)$");
    private static final Pattern SUMMARY = Pattern.compile("^\\d+ (error|warning)s?$");
    private static final Pattern CARET = Pattern.compile("^\\s*\\^\\s*$");

    private DiagnosticParser() {}

    public static List<Diagnostic> parse(String output, Path workingDir) {
        List<Diagnostic> result = new ArrayList<>();
        Builder current = null;
        for (String raw : output.split("\\R", -1)) {
            String line = raw;
            Matcher located = LOCATED.matcher(line);
            Matcher general;
            Matcher note;
            if (located.matches()) {
                flush(current, result);
                current = new Builder(severity(located.group(3)), toPath(located.group(1), workingDir),
                        Integer.parseInt(located.group(2)), located.group(4));
            } else if ((general = GENERAL.matcher(line)).matches()) {
                flush(current, result);
                current = new Builder(severity(general.group(1)), null, 0, general.group(2));
            } else if ((note = NOTE.matcher(line)).matches()) {
                flush(current, result);
                current = new Builder(Severity.NOTE, null, 0, note.group(1));
            } else if (SUMMARY.matcher(line).matches()) {
                flush(current, result);
                current = null;
            } else if (current != null) {
                current.body.add(line);
            }
        }
        flush(current, result);
        return result;
    }

    private static void flush(Builder b, List<Diagnostic> out) {
        if (b == null) {
            return;
        }
        int column = 0;
        String sourceLine = null;
        List<String> body = new ArrayList<>(b.body);
        for (int i = 0; i < body.size(); i++) {
            if (CARET.matcher(body.get(i)).matches() && i > 0) {
                column = body.get(i).indexOf('^') + 1;
                sourceLine = body.get(i - 1);
                body.remove(i);
                body.remove(i - 1);
                break;
            }
        }
        String detail = String.join("\n", body).strip();
        out.add(new Diagnostic(b.severity, b.file, b.line, column, b.message.strip(), detail, sourceLine));
    }

    private static Severity severity(String s) {
        return s.equals("error") ? Severity.ERROR : Severity.WARNING;
    }

    private static Path toPath(String s, Path workingDir) {
        try {
            Path p = Path.of(s);
            if (!p.isAbsolute() && workingDir != null) {
                p = workingDir.resolve(p);
            }
            return p.normalize();
        } catch (InvalidPathException e) {
            return null;
        }
    }

    private static final class Builder {
        final Severity severity;
        final Path file;
        final int line;
        final String message;
        final List<String> body = new ArrayList<>();

        Builder(Severity severity, Path file, int line, String message) {
            this.severity = severity;
            this.file = file;
            this.line = line;
            this.message = message;
        }
    }
}
