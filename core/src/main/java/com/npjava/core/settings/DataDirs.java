package com.npjava.core.settings;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

/** Per-user application data locations (settings and build output). Override with -Dnpjava.data=&lt;dir&gt;. */
public final class DataDirs {

    private DataDirs() {}

    public static Path dataDir() {
        String override = System.getProperty("npjava.data");
        if (override != null && !override.isBlank()) {
            return Path.of(override).toAbsolutePath();
        }
        String appData = System.getenv("APPDATA");
        if (appData != null && !appData.isBlank()) {
            return Path.of(appData, "NPJAVA");
        }
        return Path.of(System.getProperty("user.home"), ".npjava");
    }

    /** Output directory for compiled classes of a project; keeps the user's project folders free of build clutter. */
    public static Path buildDirFor(Path projectRoot) {
        String key = projectRoot.toAbsolutePath().normalize().toString();
        if (System.getProperty("os.name", "").toLowerCase().contains("win")) {
            key = key.toLowerCase();
        }
        String name = projectRoot.getFileName() == null ? "root" : projectRoot.getFileName().toString();
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return dataDir().resolve("build").resolve(name + "-" + hash(key)).resolve("classes");
    }

    private static String hash(String s) {
        try {
            byte[] d = MessageDigest.getInstance("SHA-1").digest(s.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(d, 0, 5);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
