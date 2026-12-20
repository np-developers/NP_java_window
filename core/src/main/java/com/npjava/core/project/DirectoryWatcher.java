package com.npjava.core.project;

import java.io.IOException;
import java.nio.file.ClosedWatchServiceException;
import java.nio.file.FileSystems;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardWatchEventKinds;
import java.nio.file.WatchEvent;
import java.nio.file.WatchKey;
import java.nio.file.WatchService;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * Watches a set of directories (not recursively) for files or folders being created or deleted, and reports the
 * directories that changed. Events are bundled: the callback runs once, on the watcher thread, after the changes have
 * been quiet for the debounce time (a build or a "git checkout" produces dozens of events at once).
 *
 * <p>Uses the platform {@link WatchService} (ReadDirectoryChangesW on Windows). Modifications of file contents are
 * deliberately not watched: they do not change what a file tree shows. Names starting with "." (editor temp files)
 * are ignored for the same reason.
 */
public final class DirectoryWatcher implements AutoCloseable {

    private final WatchService service;
    private final long debounceMillis;
    private final Consumer<Set<Path>> onChange;
    private final Map<Path, WatchKey> keyByDir = new HashMap<>();   // guarded by this
    private final Map<WatchKey, Path> dirByKey = new HashMap<>();   // guarded by this
    private final Thread thread;
    private volatile boolean closed;

    public DirectoryWatcher(long debounceMillis, Consumer<Set<Path>> onChange) throws IOException {
        this.service = FileSystems.getDefault().newWatchService();
        this.debounceMillis = debounceMillis;
        this.onChange = onChange;
        this.thread = new Thread(this::loop, "npjava-directory-watcher");
        this.thread.setDaemon(true);
        this.thread.start();
    }

    /** Makes exactly these directories watched: new ones are registered, ones no longer wanted are released. */
    public synchronized void setWatched(Set<Path> wanted) {
        if (closed) {
            return;
        }
        Set<Path> normalized = new HashSet<>();
        for (Path p : wanted) {
            normalized.add(p.toAbsolutePath().normalize());
        }
        for (Path dir : new HashSet<>(keyByDir.keySet())) {
            if (!normalized.contains(dir)) {
                WatchKey k = keyByDir.remove(dir);
                dirByKey.remove(k);
                k.cancel();
            }
        }
        for (Path dir : normalized) {
            if (!keyByDir.containsKey(dir) && Files.isDirectory(dir)) {
                try {
                    WatchKey k = dir.register(service, StandardWatchEventKinds.ENTRY_CREATE,
                            StandardWatchEventKinds.ENTRY_DELETE);
                    keyByDir.put(dir, k);
                    dirByKey.put(k, dir);
                } catch (IOException e) {
                    // not watchable (permissions, vanished): that folder simply does not update live
                }
            }
        }
    }

    private synchronized Path dirOf(WatchKey key) {
        return dirByKey.get(key);
    }

    private synchronized void forget(WatchKey key) {
        Path dir = dirByKey.remove(key);
        if (dir != null) {
            keyByDir.remove(dir);
        }
    }

    private void loop() {
        Set<Path> pending = new LinkedHashSet<>();
        try {
            while (!closed) {
                WatchKey key = pending.isEmpty() ? service.take() : service.poll(debounceMillis, TimeUnit.MILLISECONDS);
                if (key == null) {
                    // quiet for the debounce time: report what changed
                    Set<Path> batch = new LinkedHashSet<>(pending);
                    pending.clear();
                    try {
                        onChange.accept(batch);
                    } catch (RuntimeException e) {
                        // a failing listener must not stop the watching
                    }
                    continue;
                }
                Path dir = dirOf(key);
                if (dir != null) {
                    boolean relevant = false;
                    for (WatchEvent<?> ev : key.pollEvents()) {
                        if (ev.kind() == StandardWatchEventKinds.OVERFLOW) {
                            relevant = true;   // events were lost: re-read the whole directory
                        } else if (ev.context() instanceof Path name && !name.getFileName().toString().startsWith(".")) {
                            relevant = true;
                        }
                    }
                    if (relevant) {
                        pending.add(dir);
                    }
                }
                if (!key.reset()) {
                    // the directory itself is gone (deleted or renamed): tell its parent's listeners as well
                    forget(key);
                    if (dir != null) {
                        pending.add(dir);
                        if (dir.getParent() != null) {
                            pending.add(dir.getParent());
                        }
                    }
                }
            }
        } catch (InterruptedException | ClosedWatchServiceException e) {
            // closing
        }
    }

    @Override
    public void close() {
        closed = true;
        try {
            service.close();
        } catch (IOException ignored) {
            // already closed
        }
        thread.interrupt();
    }
}
