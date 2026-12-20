package com.npjava.core.search;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.PathMatcher;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * "Find in Files": searches the text files below a folder and reports every match with its line and column. No UI.
 * Hidden folders (starting with "."), node_modules, binary files and files over 2 MB are skipped. Run it off the UI
 * thread; it checks {@code cancelled} often, so a new search can stop an old one at once.
 */
public final class FileSearch {

    /** @param globs file name patterns such as "*.java"; empty = every text file */
    public record Query(String text, boolean matchCase, boolean wholeWord, boolean regex, List<String> globs) {}

    /** @param line and column are 1-based; matchStart is an index into lineText (which may be shortened) */
    public record Match(Path file, int line, int column, String lineText, int matchStart, int matchLength) {}

    public record Summary(int files, int matches, boolean truncated, boolean cancelled) {}

    private static final long MAX_FILE_BYTES = 2_000_000;
    private static final int MAX_PER_LINE = 20;
    private static final int MAX_LINE_TEXT = 300;
    private static final Set<String> SKIP_DIRS = Set.of("node_modules");

    private FileSearch() {}

    /** @throws IllegalArgumentException with a readable message if the query is empty or the regex is invalid */
    public static Pattern compile(Query q) {
        if (q.text() == null || q.text().isEmpty()) {
            throw new IllegalArgumentException("Type something to search for.");
        }
        String body = q.regex() ? q.text() : Pattern.quote(q.text());
        if (q.wholeWord()) {
            body = "(?<![\\w$])(?:" + body + ")(?![\\w$])";
        }
        int flags = q.matchCase() ? 0 : Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
        try {
            return Pattern.compile(body, flags);
        } catch (PatternSyntaxException e) {
            throw new IllegalArgumentException("Invalid regular expression: " + e.getDescription());
        }
    }

    public static Summary search(Path root, Query q, Consumer<Match> out, BooleanSupplier cancelled, int maxMatches) {
        Pattern pattern = compile(q);
        List<PathMatcher> globs = new ArrayList<>();
        for (String g : q.globs()) {
            String t = g.strip();
            if (!t.isEmpty()) {
                globs.add(FileSystems.getDefault().getPathMatcher("glob:" + t));
            }
        }
        State st = new State(pattern, globs, out, cancelled, maxMatches);
        walk(root, st);
        return new Summary(st.files, st.matches, st.truncated, st.cancelled);
    }

    private static final class State {
        final Pattern pattern;
        final List<PathMatcher> globs;
        final Consumer<Match> out;
        final BooleanSupplier isCancelled;
        final int max;
        int files;
        int matches;
        boolean truncated;
        boolean cancelled;

        State(Pattern pattern, List<PathMatcher> globs, Consumer<Match> out, BooleanSupplier isCancelled, int max) {
            this.pattern = pattern;
            this.globs = globs;
            this.out = out;
            this.isCancelled = isCancelled;
            this.max = max;
        }

        boolean stop() {
            if (isCancelled.getAsBoolean()) {
                cancelled = true;
            }
            return cancelled || truncated;
        }
    }

    private static void walk(Path dir, State st) {
        List<Path> entries = new ArrayList<>();
        try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir)) {
            for (Path p : ds) {
                entries.add(p);
            }
        } catch (IOException e) {
            return;
        }
        entries.sort(Comparator.comparing((Path p) -> p.getFileName().toString().toLowerCase()));
        List<Path> dirs = new ArrayList<>();
        for (Path p : entries) {
            if (st.stop()) {
                return;
            }
            String name = p.getFileName().toString();
            if (Files.isDirectory(p)) {
                if (!name.startsWith(".") && !SKIP_DIRS.contains(name)) {
                    dirs.add(p);
                }
            } else if (Files.isRegularFile(p) && wanted(p, st)) {
                searchFile(p, st);
            }
        }
        for (Path d : dirs) {
            if (st.stop()) {
                return;
            }
            walk(d, st);
        }
    }

    private static boolean wanted(Path file, State st) {
        if (file.getFileName().toString().startsWith(".")) {
            return false;
        }
        if (st.globs.isEmpty()) {
            return true;
        }
        for (PathMatcher m : st.globs) {
            if (m.matches(file.getFileName())) {
                return true;
            }
        }
        return false;
    }

    private static void searchFile(Path file, State st) {
        byte[] bytes;
        try {
            if (Files.size(file) > MAX_FILE_BYTES) {
                return;
            }
            bytes = Files.readAllBytes(file);
        } catch (IOException e) {
            return;
        }
        int probe = Math.min(bytes.length, 4096);
        for (int i = 0; i < probe; i++) {
            if (bytes[i] == 0) {
                return;   // binary (.class, images, ...)
            }
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        boolean counted = false;
        int lineNo = 0;
        int pos = 0;
        while (pos <= text.length()) {
            int end = text.indexOf('\n', pos);
            if (end < 0) {
                end = text.length();
            }
            lineNo++;
            String line = text.substring(pos, end);
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            Matcher m = st.pattern.matcher(line);
            int perLine = 0;
            while (m.find() && perLine < MAX_PER_LINE) {
                if (m.end() == m.start()) {
                    continue;
                }
                if (!counted) {
                    counted = true;
                    st.files++;
                }
                perLine++;
                st.matches++;
                st.out.accept(toMatch(file, lineNo, line, m.start(), m.end() - m.start()));
                if (st.matches >= st.max) {
                    st.truncated = true;
                    return;
                }
            }
            if ((lineNo & 0x3FF) == 0 && st.stop()) {
                return;
            }
            if (end >= text.length()) {
                break;
            }
            pos = end + 1;
        }
    }

    private static Match toMatch(Path file, int lineNo, String line, int start, int length) {
        if (line.length() <= MAX_LINE_TEXT) {
            return new Match(file, lineNo, start + 1, line, start, length);
        }
        int from = Math.max(0, start - 100);
        int to = Math.min(line.length(), from + MAX_LINE_TEXT);
        String shown = (from > 0 ? "\u2026" : "") + line.substring(from, to) + (to < line.length() ? "\u2026" : "");
        int shownStart = start - from + (from > 0 ? 1 : 0);
        return new Match(file, lineNo, start + 1, shown, shownStart, Math.min(length, shown.length() - shownStart));
    }
}
