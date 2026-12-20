package com.npjava.core.completion;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The complete public API (all exported public classes) of one JDK, for class suggestions and auto-import.
 *
 * <p>The list is produced by that JDK's own {@code java} (a tiny program reads the module image through the built-in
 * {@code jrt:} file system), so it is exact for the chosen JDK whatever its version, and the IDE's own runtime does
 * not need to match. It takes a second or two, so the result is cached on disk per JDK; use it off the UI thread.
 */
public final class JdkIndex {

    /** @param kind "class", "interface", "enum" or "@interface" */
    public record Entry(String fqn, String kind) {}

    private static final String CACHE_VERSION = "v2";

    /** The program that is run by the JDK that is being indexed (Java source launcher, JDK 11 or newer). */
    private static final String INDEXER = """
            import java.io.InputStream;
            import java.lang.module.ModuleDescriptor;
            import java.net.URI;
            import java.nio.file.*;
            import java.util.*;

            public class JdkIndexer {
                public static void main(String[] args) throws Exception {
                    FileSystem fs = FileSystems.getFileSystem(URI.create("jrt:/"));
                    Path modules = fs.getPath("/modules");
                    List<String> lines = new ArrayList<>();
                    try (DirectoryStream<Path> mods = Files.newDirectoryStream(modules)) {
                        for (Path mod : mods) {
                            Path info = mod.resolve("module-info.class");
                            if (!Files.exists(info)) continue;
                            ModuleDescriptor d;
                            try (InputStream in = Files.newInputStream(info)) { d = ModuleDescriptor.read(in); }
                            for (ModuleDescriptor.Exports e : d.exports()) {
                                if (e.isQualified() || !keep(e.source())) continue;
                                Path dir = mod.resolve(e.source().replace('.', '/'));
                                if (!Files.isDirectory(dir)) continue;
                                try (DirectoryStream<Path> ds = Files.newDirectoryStream(dir, "*.class")) {
                                    for (Path f : ds) {
                                        String n = f.getFileName().toString();
                                        n = n.substring(0, n.length() - 6);
                                        if (n.indexOf('$') >= 0 || n.equals("module-info") || n.equals("package-info")) continue;
                                        int flags = flags(Files.readAllBytes(f));
                                        if ((flags & 0x0001) == 0) continue;
                                        String kind = (flags & 0x2000) != 0 ? "@interface"
                                                : (flags & 0x0200) != 0 ? "interface"
                                                : (flags & 0x4000) != 0 ? "enum" : "class";
                                        lines.add(e.source() + "." + n + "\\t" + kind);
                                    }
                                }
                            }
                        }
                    }
                    Collections.sort(lines);
                    Files.write(Path.of(args[0]), lines);
                }

                /** The API a program is written against; internal and tool packages (sun.*, jdk.*, com.sun.tools...) are left out. */
                static boolean keep(String pkg) {
                    return pkg.startsWith("java.") || pkg.startsWith("javax.") || pkg.startsWith("org.w3c.")
                            || pkg.startsWith("org.xml.") || pkg.startsWith("org.ietf.") || pkg.equals("com.sun.net.httpserver");
                }

                static int u2(byte[] b, int p) { return ((b[p] & 0xff) << 8) | (b[p + 1] & 0xff); }

                static int flags(byte[] b) {
                    int p = 10;
                    int n = u2(b, 8);
                    for (int i = 1; i < n; i++) {
                        int tag = b[p++] & 0xff;
                        switch (tag) {
                            case 1 -> p += 2 + u2(b, p);
                            case 3, 4, 9, 10, 11, 12, 17, 18 -> p += 4;
                            case 5, 6 -> { p += 8; i++; }
                            case 7, 8, 16, 19, 20 -> p += 2;
                            case 15 -> p += 3;
                            default -> throw new IllegalStateException("constant pool tag " + tag);
                        }
                    }
                    return u2(b, p);
                }
            }
            """;

    private JdkIndex() {}

    /** The cached index if there is one, otherwise it is built (and cached). Empty if this JDK cannot be read. */
    public static List<Entry> loadOrBuild(Path jdkHome, Path cacheDir) {
        try {
            Path cache = cacheDir.resolve("jdk-index-" + key(jdkHome) + ".txt");
            if (Files.isRegularFile(cache)) {
                List<Entry> cached = read(cache);
                if (!cached.isEmpty()) {
                    return cached;
                }
            }
            Files.createDirectories(cacheDir);
            Path tmp = cacheDir.resolve("jdk-index-" + key(jdkHome) + ".tmp");
            if (!run(jdkHome, tmp, cacheDir)) {
                return List.of();
            }
            List<Entry> built = read(tmp);
            if (!built.isEmpty()) {
                Files.move(tmp, cache, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            Files.deleteIfExists(tmp);
            return built;
        } catch (IOException | RuntimeException e) {
            return List.of();
        }
    }

    private static boolean run(Path jdkHome, Path out, Path workDir) throws IOException {
        Path launcher = jdkHome.resolve("bin").resolve("javaw.exe");
        if (!Files.isRegularFile(launcher)) {
            launcher = jdkHome.resolve("bin").resolve(Files.isRegularFile(jdkHome.resolve("bin").resolve("java.exe")) ? "java.exe" : "java");
        }
        Path source = workDir.resolve("JdkIndexer.java");
        Files.writeString(source, INDEXER, StandardCharsets.UTF_8);
        Files.deleteIfExists(out);
        ProcessBuilder pb = new ProcessBuilder(launcher.toString(), "-XX:TieredStopAtLevel=1", "-Xshare:auto",
                source.toString(), out.toString());
        pb.redirectErrorStream(true);
        pb.redirectOutput(ProcessBuilder.Redirect.DISCARD);
        Process p = pb.start();
        try {
            if (!p.waitFor(90, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                return false;
            }
            return p.exitValue() == 0 && Files.isRegularFile(out);
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            return false;
        } finally {
            Files.deleteIfExists(source);
        }
    }

    static List<Entry> read(Path file) throws IOException {
        List<Entry> out = new ArrayList<>();
        for (String line : Files.readAllLines(file, StandardCharsets.UTF_8)) {
            int tab = line.indexOf('\t');
            if (tab > 0) {
                out.add(new Entry(line.substring(0, tab), line.substring(tab + 1)));
            }
        }
        return out;
    }

    /** Identifies a JDK installation: its folder plus the size and date of its module image (changes when updated). */
    private static String key(Path jdkHome) {
        String id = jdkHome.toAbsolutePath().normalize().toString().toLowerCase() + "|" + CACHE_VERSION;
        try {
            Path modules = jdkHome.resolve("lib").resolve("modules");
            if (Files.isRegularFile(modules)) {
                id += "|" + Files.size(modules) + "|" + Files.getLastModifiedTime(modules).toMillis();
            }
            byte[] d = MessageDigest.getInstance("SHA-1").digest(id.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 6);
        } catch (IOException | NoSuchAlgorithmException e) {
            return "default";
        }
    }
}
