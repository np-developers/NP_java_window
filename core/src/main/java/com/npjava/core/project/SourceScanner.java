package com.npjava.core.project;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/** Package declarations, source roots and source discovery. */
public final class SourceScanner {

    private static final Pattern PACKAGE = Pattern.compile("(?m)^\\s*(?:@\\w+(?:\\([^)]*\\))?\\s*)*package\\s+([\\w.]+)\\s*;");

    private SourceScanner() {}

    public static String readSource(Path file) throws IOException {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }

    public static Optional<String> packageOf(String source) {
        Matcher m = PACKAGE.matcher(JavaLexical.blank(source));
        return m.find() ? Optional.of(m.group(1)) : Optional.empty();
    }

    /**
     * The directory that is the root of the package tree containing {@code file}. For {@code src/com/x/A.java} with
     * {@code package com.x;} this is {@code src}. Without a (matching) package declaration it is the file's folder.
     */
    public static Path sourceRootOf(Path file) throws IOException {
        Path abs = file.toAbsolutePath().normalize();
        Path dir = abs.getParent();
        Optional<String> pkg = packageOf(readSource(abs));
        if (pkg.isEmpty()) {
            return dir;
        }
        String[] parts = pkg.get().split("\\.");
        Path cursor = dir;
        for (int i = parts.length - 1; i >= 0; i--) {
            if (cursor == null || cursor.getFileName() == null || !cursor.getFileName().toString().equals(parts[i])) {
                return dir; // directory layout does not match the package; javac does not require it, so stay put
            }
            cursor = cursor.getParent();
        }
        return cursor == null ? dir : cursor;
    }

    /** All {@code .java} files below root, skipping hidden folders (.git, .idea, ...) and node_modules. */
    public static List<Path> collectSources(Path root) throws IOException {
        List<Path> out = new ArrayList<>();
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                if (!dir.equals(root)) {
                    String name = dir.getFileName().toString();
                    if (name.startsWith(".") || name.equals("node_modules")) {
                        return FileVisitResult.SKIP_SUBTREE;
                    }
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                if (attrs.isRegularFile() && file.getFileName().toString().endsWith(".java")) {
                    out.add(file.toAbsolutePath().normalize());
                }
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult visitFileFailed(Path file, IOException exc) {
                return FileVisitResult.CONTINUE;
            }
        });
        out.sort(Comparator.comparing(Path::toString));
        return out;
    }

    /** Jars in {@code <root>/lib}, added automatically to the classpath if that folder exists. */
    public static List<Path> libraryJars(Path root) {
        Path lib = root.resolve("lib");
        if (!Files.isDirectory(lib)) {
            return List.of();
        }
        try (Stream<Path> s = Files.list(lib)) {
            return s.filter(p -> p.getFileName().toString().toLowerCase().endsWith(".jar"))
                    .map(p -> p.toAbsolutePath().normalize()).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    /** True if the file's folder structure matches its package declaration (or it has none). */
    public static boolean layoutMatchesPackage(Path file) throws IOException {
        Path abs = file.toAbsolutePath().normalize();
        Optional<String> pkg = packageOf(readSource(abs));
        if (pkg.isEmpty()) {
            return true;
        }
        String[] parts = pkg.get().split("\\.");
        Path cursor = abs.getParent();
        for (int i = parts.length - 1; i >= 0; i--) {
            if (cursor == null || cursor.getFileName() == null || !cursor.getFileName().toString().equals(parts[i])) {
                return false;
            }
            cursor = cursor.getParent();
        }
        return true;
    }

    /** Where the file belongs according to its package declaration: {@code <its folder>/<pkg as folders>/<name>}. */
    public static Path packageTarget(Path file) throws IOException {
        Path abs = file.toAbsolutePath().normalize();
        Optional<String> pkg = packageOf(readSource(abs));
        Path dir = abs.getParent();
        if (pkg.isEmpty()) {
            return abs;
        }
        for (String part : pkg.get().split("\\.")) {
            dir = dir.resolve(part);
        }
        return dir.resolve(abs.getFileName());
    }
}
