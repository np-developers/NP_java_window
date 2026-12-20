package com.npjava.core.project;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds {@code public static void main(String[] args)} entry points in source files, correctly attributing them to
 * the enclosing (possibly nested) type and package. Comments and string literals are ignored.
 */
public final class MainClassFinder {

    /** @param binaryName name to pass to {@code java}, e.g. {@code com.example.App} or {@code com.example.Outer$Inner} */
    public record Candidate(String binaryName, Path file, int line) {
        @Override
        public String toString() {
            return binaryName + "  (" + (file == null ? "?" : file.getFileName()) + ":" + line + ")";
        }
    }

    private static final Pattern DECL = Pattern.compile("\\b(class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern MAIN = Pattern.compile(
            "\\bstatic\\s+(?:(?:public|protected|private|final|synchronized|strictfp)\\s+)*void\\s+main\\s*\\(\\s*(?:final\\s+)?String\\s*"
                    + "(?:\\[\\s*\\]\\s*[\\w$]+|\\.\\.\\.\\s*[\\w$]+|[\\w$]+\\s*\\[\\s*\\])\\s*\\)");

    /** Java 25 (JEP 512): {@code void main()}, {@code void main(String[])}, instance or static, any non-private access. */
    private static final Pattern MODERN_MAIN = Pattern.compile(
            "(?:\\b(?:public|protected|static|final|synchronized|strictfp|private)\\s+)*\\bvoid\\s+main\\s*\\(\\s*"
                    + "(?:(?:final\\s+)?String\\s*(?:\\[\\s*\\]\\s*[\\w$]+|\\.\\.\\.\\s*[\\w$]+|[\\w$]+\\s*\\[\\s*\\]))?\\s*\\)");

    private record Decl(String name, int open, int close) {
        boolean contains(int pos) {
            return open < pos && pos < close;
        }
    }

    private MainClassFinder() {}

    public static List<Candidate> find(Path file) throws IOException {
        return find(SourceScanner.readSource(file), file, false);
    }

    /** @param modern also accept the Java 25 forms: {@code void main()} / instance main, and top-level main in a file without a class. */
    public static List<Candidate> find(Path file, boolean modern) throws IOException {
        return find(SourceScanner.readSource(file), file, modern);
    }

    public static List<Candidate> findAll(List<Path> files) throws IOException {
        return findAll(files, false);
    }

    public static List<Candidate> findAll(List<Path> files, boolean modern) throws IOException {
        List<Candidate> all = new ArrayList<>();
        for (Path f : files) {
            all.addAll(find(f, modern));
        }
        return all;
    }

    public static List<Candidate> find(String source, Path file) {
        return find(source, file, false);
    }

    public static List<Candidate> find(String source, Path file, boolean modern) {
        String code = JavaLexical.blank(source);
        String pkg = SourceScanner.packageOf(source).orElse("");

        List<Decl> decls = new ArrayList<>();
        Matcher dm = DECL.matcher(code);
        while (dm.find()) {
            int open = code.indexOf('{', dm.end());
            if (open < 0) {
                continue;
            }
            int close = matchingBrace(code, open);
            decls.add(new Decl(dm.group(2), open, close));
        }
        decls.sort(Comparator.comparingInt(Decl::open));

        List<Candidate> out = new ArrayList<>();
        Matcher mm = (modern ? MODERN_MAIN : MAIN).matcher(code);
        while (mm.find()) {
            int pos = mm.start();
            if (modern && mm.group().startsWith("private") || modern && mm.group().contains("private ")) {
                continue; // a private main is never a launch entry point
            }
            List<Decl> chain = new ArrayList<>();
            for (Decl d : decls) {
                if (d.contains(pos)) {
                    chain.add(d); // sorted by open position => outermost first
                }
            }
            StringBuilder name = new StringBuilder();
            if (!pkg.isEmpty()) {
                name.append(pkg).append('.');
            }
            if (chain.isEmpty()) {
                if (!modern || file == null || file.getFileName() == null) {
                    continue;
                }
                // compact source file: the class is implicit and named after the file
                String stem = file.getFileName().toString();
                name.append(stem.endsWith(".java") ? stem.substring(0, stem.length() - 5) : stem);
            }
            for (int i = 0; i < chain.size(); i++) {
                if (i > 0) {
                    name.append('$');
                }
                name.append(chain.get(i).name());
            }
            int line = 1;
            for (int i = 0; i < pos; i++) {
                if (code.charAt(i) == '\n') {
                    line++;
                }
            }
            out.add(new Candidate(name.toString(), file, line));
        }
        return out;
    }

    private static int matchingBrace(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return code.length();
    }
}
