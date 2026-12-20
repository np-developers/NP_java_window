package com.npjava.core.run;

import com.npjava.core.jdk.JdkInstallation;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * A running user program, executed by the real {@code java} executable of the JDK in its own process.
 *
 * <ul>
 *   <li>stdout and stderr are pumped by two daemon threads, in raw chunks (so prompts without a trailing newline
 *       appear immediately) and never block each other: no pipe deadlock.</li>
 *   <li>stdin is a pipe: {@link #sendInput} makes interactive programs (Scanner, BufferedReader) work.</li>
 *   <li>{@link #stop} terminates the whole process tree.</li>
 * </ul>
 *
 * <p>Security note: the program runs with the full OS permissions of the current user (no sandbox).
 */
public final class RunSession {

    public enum Stream { STDOUT, STDERR }

    public record Exit(int exitCode, boolean stoppedByUser, Duration elapsed) {}

    public interface Listener {
        /** Called from a background thread. */
        void onOutput(Stream stream, String text);

        /** Called once, from a background thread, after the process ended and all output was delivered. */
        void onExit(Exit exit);
    }

    private final Process process;
    private final List<String> command;
    private final Listener listener;
    private final Instant started = Instant.now();
    private volatile boolean stopRequested;

    private RunSession(Process process, List<String> command, Listener listener) {
        this.process = process;
        this.command = command;
        this.listener = listener;
    }

    public static RunSession start(JdkInstallation jdk, RunRequest request, Listener listener) throws IOException {
        List<String> command = new ArrayList<>();
        command.add(jdk.java().toString());
        command.addAll(request.arguments());
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.directory(request.workingDir().toFile());
        Process p = pb.start();
        RunSession s = new RunSession(p, List.copyOf(command), listener);
        Thread out = s.pump(p.getInputStream(), Stream.STDOUT);
        Thread err = s.pump(p.getErrorStream(), Stream.STDERR);
        Thread waiter = new Thread(() -> s.awaitAndNotify(out, err), "npjava-run-waiter");
        waiter.setDaemon(true);
        waiter.start();
        return s;
    }

    /** The exact command line that was executed (first element is the java executable). */
    public List<String> command() {
        return command;
    }

    public boolean isRunning() {
        return process.isAlive();
    }

    /** Writes text to the program's stdin (UTF-8). Include "\n" yourself. @return false if the program has ended. */
    public synchronized boolean sendInput(String text) {
        if (!process.isAlive()) {
            return false;
        }
        try {
            OutputStream os = process.getOutputStream();
            os.write(text.getBytes(StandardCharsets.UTF_8));
            os.flush();
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Signals end-of-input (like Ctrl+D / Ctrl+Z). */
    public synchronized void closeInput() {
        try {
            process.getOutputStream().close();
        } catch (IOException ignored) {
            // already closed
        }
    }

    /** Terminates the program and any child processes it started. Returns immediately. */
    public void stop() {
        stopRequested = true;
        List<ProcessHandle> descendants = process.descendants().toList();
        descendants.forEach(ProcessHandle::destroy);
        process.destroy();
        Thread killer = new Thread(() -> {
            try {
                if (!process.waitFor(1500, TimeUnit.MILLISECONDS)) {
                    descendants.forEach(ProcessHandle::destroyForcibly);
                    process.descendants().forEach(ProcessHandle::destroyForcibly);
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }, "npjava-run-killer");
        killer.setDaemon(true);
        killer.start();
    }

    /** Blocks until the process has ended and the exit callback has been delivered (test helper). */
    public boolean awaitExit(Duration timeout) throws InterruptedException {
        return process.waitFor(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private Thread pump(InputStream in, Stream which) {
        Thread t = new Thread(() -> {
            try (Reader r = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                char[] buf = new char[4096];
                int n;
                while ((n = r.read(buf)) != -1) {
                    listener.onOutput(which, new String(buf, 0, n));
                }
            } catch (IOException ignored) {
                // stream closed because the process ended or was killed
            }
        }, "npjava-run-" + which.name().toLowerCase());
        t.setDaemon(true);
        t.start();
        return t;
    }

    private void awaitAndNotify(Thread out, Thread err) {
        int code;
        try {
            code = process.waitFor();
            // Deliver all remaining output before announcing the exit. Bounded, in case a surviving
            // grandchild process keeps the pipe open.
            out.join(3000);
            err.join(3000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        listener.onExit(new Exit(code, stopRequested, Duration.between(started, Instant.now())));
    }
}
