package com.npjava.ui;

import com.npjava.core.project.SourceScanner;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Texts of the .java files of the open project, for code completion across files. Loaded in the background and
 * refreshed at most every few seconds; the editor never waits for disk.
 */
final class ProjectSources {

    private static final int MAX_FILES = 400;
    private static final long MAX_BYTES = 400_000;
    private static final long REFRESH_MS = 3000;

    private final Supplier<Path> root;
    private final AtomicBoolean loading = new AtomicBoolean();
    private volatile Map<Path, String> files = Map.of();
    private volatile long lastStart;

    ProjectSources(Supplier<Path> root) {
        this.root = root;
    }

    /** Texts of all project files except {@code current}. May be empty until the first background load finished. */
    List<String> others(Path current) {
        refreshIfStale();
        Path cur = current == null ? null : current.toAbsolutePath().normalize();
        List<String> out = new ArrayList<>();
        for (Map.Entry<Path, String> e : files.entrySet()) {
            if (!e.getKey().equals(cur)) {
                out.add(e.getValue());
            }
        }
        return out;
    }

    private void refreshIfStale() {
        long now = System.currentTimeMillis();
        if (now - lastStart < REFRESH_MS || !loading.compareAndSet(false, true)) {
            return;
        }
        lastStart = now;
        Path dir = root.get();
        Thread t = new Thread(() -> {
            try {
                Map<Path, String> loaded = new LinkedHashMap<>();
                if (dir != null && Files.isDirectory(dir)) {
                    for (Path p : SourceScanner.collectSources(dir)) {
                        if (loaded.size() >= MAX_FILES) {
                            break;
                        }
                        if (Files.size(p) <= MAX_BYTES) {
                            loaded.put(p, SourceScanner.readSource(p));
                        }
                    }
                }
                files = loaded;
            } catch (IOException | RuntimeException ignored) {
                // keep the previous snapshot
            } finally {
                loading.set(false);
            }
        }, "npjava-project-sources");
        t.setDaemon(true);
        t.start();
    }
}
