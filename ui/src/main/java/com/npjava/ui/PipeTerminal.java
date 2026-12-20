package com.npjava.ui;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Fallback terminal used only if the native pseudo terminal cannot be started. Embedded command prompt (cmd.exe on Windows). It runs in the open project folder and has the bundled JDK on its PATH,
 * so {@code javac} and {@code java} work there.
 *
 * <p>cmd.exe is connected through plain pipes, not a real console: ordinary commands, batch files, javac/java, git, ...
 * work; full-screen programs (vim, top, ...) do not. Ctrl+C stops the program that is running inside the prompt.
 * Type {@code exit} to close the shell; press Enter afterwards to start a new one.
 */
final class PipeTerminal extends InlineTerminal {

    private static final boolean WINDOWS = System.getProperty("os.name", "").toLowerCase().contains("win");
    private static Charset shellCharset;

    private Supplier<Path> workDir = () -> null;
    private Path jdkHome;
    private volatile Process process;
    private OutputStream stdin;
    private boolean everStarted;

    void configure(Supplier<Path> workDir, Path jdkHome) {
        this.workDir = workDir;
        this.jdkHome = jdkHome;
    }

    /** Starts the shell the first time the Terminal tab is shown. */
    void ensureStarted() {
        if (!everStarted) {
            everStarted = true;
            start();
        }
        setInputEnabled(true);
        focusInput();
    }

    void shutdown() {
        Process p = process;
        if (p != null) {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        }
    }

    // ------------------------------------------------------------------ process handling

    private void start() {
        Path dir = workDir.get();
        if (dir == null || !Files.isDirectory(dir)) {
            dir = Path.of(System.getProperty("user.home"));
        }
        try {
            Charset cs = shellCharset();
            ProcessBuilder pb = new ProcessBuilder(WINDOWS ? List.of("cmd.exe") : List.of("/bin/sh", "-i"));
            pb.directory(dir.toFile());
            pb.redirectErrorStream(true);
            if (jdkHome != null) {
                Map<String, String> env = pb.environment();
                env.put("JAVA_HOME", jdkHome.toString());
                String old = env.get("PATH");
                env.put("PATH", jdkHome.resolve("bin") + java.io.File.pathSeparator + (old == null ? "" : old));
            }
            Process p = pb.start();
            process = p;
            stdin = p.getOutputStream();
            Thread pump = new Thread(() -> pump(p, cs), "npjava-terminal-out");
            pump.setDaemon(true);
            pump.start();
        } catch (IOException e) {
            write("stderr", "Could not start the shell: " + e.getMessage() + "\n");
        }
    }

    private void pump(Process p, Charset cs) {
        try (Reader r = new InputStreamReader(p.getInputStream(), cs)) {
            char[] buf = new char[4096];
            int n;
            while ((n = r.read(buf)) != -1) {
                write("stdout", new String(buf, 0, n));
            }
        } catch (IOException ignored) {
            // shell ended
        }
        int code = -1;
        try {
            code = p.waitFor();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        write("info", "\n[Terminal closed (exit code " + code + "). Press Enter to start a new one.]\n");
    }

    @Override
    protected void handleLine(String line) {
        Process p = process;
        if (p == null || !p.isAlive()) {
            start();
            return;
        }
        String toSend = line;
        if (line.strip().equalsIgnoreCase("cls") || line.strip().equalsIgnoreCase("clear")) {
            clear();
            toSend = "";                       // an empty line makes the shell print a fresh prompt
        }
        try {
            stdin.write((toSend + (WINDOWS ? "\r\n" : "\n")).getBytes(shellCharset()));
            stdin.flush();
        } catch (IOException e) {
            write("stderr", "Could not send input: " + e.getMessage() + "\n");
        }
    }

    @Override
    protected void handleInterrupt() {
        Process p = process;
        if (p == null || !p.isAlive()) {
            return;
        }
        // Stop what the shell is running, but keep the shell (and the console host process Windows may attach to it).
        p.descendants()
                .filter(h -> !h.info().command().map(c -> c.toLowerCase().endsWith("conhost.exe")).orElse(false))
                .forEach(ProcessHandle::destroyForcibly);
        write("info", "^C\n");
    }

    @Override
    protected void handleEndOfInput() {
        // Ctrl+D: close the shell's input, which ends it.
        try {
            if (stdin != null) {
                stdin.close();
            }
        } catch (IOException ignored) {
            // already closed
        }
    }

    // ------------------------------------------------------------------ encoding

    /** cmd.exe talks in the OEM code page of the console (e.g. 437/850), not in UTF-8 or the ANSI code page. */
    private static synchronized Charset shellCharset() {
        if (shellCharset != null) {
            return shellCharset;
        }
        Charset cs = Charset.defaultCharset();
        if (!WINDOWS) {
            cs = StandardCharsets.UTF_8;
        } else {
            try {
                Process p = new ProcessBuilder("cmd.exe", "/c", "chcp").redirectErrorStream(true).start();
                p.getOutputStream().close();
                String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
                p.waitFor(5, TimeUnit.SECONDS);
                Matcher m = Pattern.compile("(\\d{3,5})").matcher(out);
                if (m.find()) {
                    String cp = m.group(1);
                    cs = "65001".equals(cp) ? StandardCharsets.UTF_8 : Charset.forName("cp" + cp);
                }
            } catch (Exception ignored) {
                // keep the default charset
            }
        }
        shellCharset = cs;
        return cs;
    }
}
