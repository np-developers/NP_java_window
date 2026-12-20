package com.npjava.core.settings;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;

/** User settings stored as a properties file in the per-user data directory. */
public final class AppSettings {

    private final Path file;
    private final Properties props = new Properties();

    private AppSettings(Path file) {
        this.file = file;
    }

    public static AppSettings load() {
        return load(DataDirs.dataDir().resolve("settings.properties"));
    }

    public static AppSettings load(Path file) {
        AppSettings s = new AppSettings(file);
        if (Files.isRegularFile(file)) {
            try (InputStream in = Files.newInputStream(file)) {
                s.props.load(new java.io.InputStreamReader(in, java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException | IllegalArgumentException ignored) {
                // corrupt settings: start from defaults
            }
        }
        return s;
    }

    public void save() throws IOException {
        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        try (OutputStream out = Files.newOutputStream(tmp);
             java.io.Writer w = new java.io.OutputStreamWriter(out, java.nio.charset.StandardCharsets.UTF_8)) {
            props.store(w, "NPJAVA settings");
        }
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
    }

    public String get(String key, String def) {
        return props.getProperty(key, def);
    }

    public void set(String key, String value) {
        if (value == null) {
            props.remove(key);
        } else {
            props.setProperty(key, value);
        }
    }

    public int getInt(String key, int def) {
        try {
            return Integer.parseInt(props.getProperty(key, "").trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    public void setInt(String key, int value) {
        props.setProperty(key, Integer.toString(value));
    }

    public boolean getBool(String key, boolean def) {
        String v = props.getProperty(key);
        return v == null ? def : Boolean.parseBoolean(v);
    }

    public void setBool(String key, boolean value) {
        props.setProperty(key, Boolean.toString(value));
    }

    public List<String> getList(String key) {
        List<String> out = new ArrayList<>();
        for (int i = 0; ; i++) {
            String v = props.getProperty(key + "." + i);
            if (v == null) {
                break;
            }
            out.add(v);
        }
        return out;
    }

    public void setList(String key, List<String> values) {
        for (String k : new ArrayList<>(props.stringPropertyNames())) {
            if (k.startsWith(key + ".") && k.substring(key.length() + 1).matches("\\d+")) {
                props.remove(k);
            }
        }
        for (int i = 0; i < values.size(); i++) {
            props.setProperty(key + "." + i, values.get(i));
        }
    }
}
