package com.npjava.core.build;

import com.npjava.core.jdk.JdkInstallation;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Compiles with the real {@code javac} executable of a {@link JdkInstallation}, in a separate process.
 *
 * <ul>
 *   <li>Arguments are passed as a list (never through a shell) and via an {@code @argfile}, so paths with spaces and
 *       very long source lists are safe.</li>
 *   <li>The output directory is emptied first, so a failed compile can never leave stale classes to be executed.</li>
 *   <li>The call blocks; run it off the UI thread. Interrupting the thread kills javac.</li>
 * </ul>
 */
public final class JavacCompiler {

    /** Marker file proving a directory is an NPJAVA output directory and therefore safe to wipe. */
    static final String MARKER = ".npjava-output";

    private final JdkInstallation jdk;

    public JavacCompiler(JdkInstallation jdk) {
        this.jdk = jdk;
    }

    public CompileResult compile(CompileRequest req) throws IOException, InterruptedException {
        Instant start = Instant.now();
        if (req.outputDir() != null) {
            prepareOutputDir(req.outputDir()); // null = no -d: javac writes each .class next to its .java
        }

        List<String> options = new ArrayList<>();
        options.add("-encoding");
        options.add("UTF-8");
        if (req.outputDir() != null) {
            options.add("-d");
            options.add(req.outputDir().toString());
        } else if (req.classRoot() != null) {
            Files.createDirectories(req.classRoot());
            options.add("-d");
            options.add(req.classRoot().toString());
        }
        if (req.noImplicit()) {
            options.add("-implicit:none");
        }
        options.add("-Xlint:" + (req.allLints() ? "all" : "deprecation,unchecked"));
        if (req.release() != null) {
            options.add("--release");
            options.add(String.valueOf(req.release()));
        }
        if (!req.classpath().isEmpty()) {
            options.add("-classpath");
            options.add(join(req.classpath()));
        }
        if (!req.sourcePath().isEmpty()) {
            options.add("-sourcepath");
            options.add(join(req.sourcePath()));
        }
        req.sources().forEach(p -> options.add(p.toAbsolutePath().toString()));

        Path argFile = Files.createTempFile("npjava-javac-", ".args");
        try {
            Files.writeString(argFile, options.stream().map(JavacCompiler::quote).collect(Collectors.joining("\n")),
                    StandardCharsets.UTF_8);
            List<String> command = List.of(jdk.javac().toString(),
                    "-J-Dfile.encoding=UTF-8", "-J-Dstdout.encoding=UTF-8", "-J-Dstderr.encoding=UTF-8",
                    "@" + argFile);

            ProcessBuilder pb = new ProcessBuilder(command).redirectErrorStream(true);
            pb.directory(req.workingDir().toFile());
            Process process = pb.start();
            process.getOutputStream().close();

            StringBuilder output = new StringBuilder();
            Thread reader = new Thread(() -> drain(process.getInputStream(), output), "npjava-javac-reader");
            reader.setDaemon(true);
            reader.start();
            int exit;
            try {
                exit = process.waitFor();
                reader.join(5000);
            } catch (InterruptedException e) {
                process.destroyForcibly();
                throw e;
            }
            String text;
            synchronized (output) {
                text = output.toString();
            }
            List<Diagnostic> diagnostics = DiagnosticParser.parse(text, req.workingDir());
            // Cross-check exit code: javac exits 0 only when there were no errors.
            return new CompileResult(exit == 0, exit, diagnostics, text, command, req.outputDir(),
                    Duration.between(start, Instant.now()));
        } finally {
            Files.deleteIfExists(argFile);
        }
    }

    /** Creates the output directory, or empties it. Refuses to wipe a non-empty directory it did not create. */
    static void prepareOutputDir(Path dir) throws IOException {
        Path abs = dir.toAbsolutePath().normalize();
        if (abs.getParent() == null) {
            throw new IOException("Refusing to use a filesystem root as output directory: " + abs);
        }
        if (Files.exists(abs)) {
            if (!Files.isDirectory(abs)) {
                throw new IOException("Output path is not a directory: " + abs);
            }
            boolean empty;
            try (DirectoryStream<Path> ds = Files.newDirectoryStream(abs)) {
                empty = !ds.iterator().hasNext();
            }
            if (!empty && !Files.exists(abs.resolve(MARKER))) {
                throw new IOException("Refusing to clean '" + abs + "': it was not created by NPJAVA.");
            }
            try (Stream<Path> walk = Files.walk(abs)) {
                for (Path p : (Iterable<Path>) walk.sorted(Comparator.reverseOrder())::iterator) {
                    if (!p.equals(abs)) {
                        Files.delete(p);
                    }
                }
            }
        } else {
            Files.createDirectories(abs);
        }
        Files.writeString(abs.resolve(MARKER), "NPJAVA build output; contents are deleted on every build.\n");
    }

    private static void drain(InputStream in, StringBuilder sink) {
        try (var r = new java.io.InputStreamReader(in, StandardCharsets.UTF_8)) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) {
                synchronized (sink) {
                    sink.append(buf, 0, n);
                }
            }
        } catch (IOException ignored) {
            // stream closed because the process was killed
        }
    }

    private static String join(List<Path> paths) {
        return paths.stream().map(Path::toString).collect(Collectors.joining(java.io.File.pathSeparator));
    }

    /** javac @argfile syntax: quote every argument; backslash and double quote are escaped inside quotes. */
    static String quote(String arg) {
        return "\"" + arg.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }
}
