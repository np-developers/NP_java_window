package com.npjava.ui;

import javafx.scene.text.Font;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The code font chosen in Settings. Five coding fonts (SIL Open Font License) are built into the app, so they work on any
 * PC without installing anything.
 */
final class Fonts {

    /** Built-in fonts: family name -> files in the app (resources/com/npjava/ui/fonts). */
    private static final Map<String, List<String>> BUNDLED = new LinkedHashMap<>();

    static {
        BUNDLED.put("JetBrains Mono", List.of("JetBrainsMono-Regular.ttf", "JetBrainsMono-Bold.ttf"));
        BUNDLED.put("IBM Plex Mono", List.of("IBMPlexMono-Regular.ttf", "IBMPlexMono-Bold.ttf"));
        BUNDLED.put("Geist Mono", List.of("GeistMono-Regular.ttf", "GeistMono-Bold.ttf"));
        BUNDLED.put("Red Hat Mono", List.of("RedHatMono-Regular.ttf", "RedHatMono-Bold.ttf"));
        BUNDLED.put("DM Mono", List.of("DMMono-Regular.ttf"));
    }

    /** The coding fonts offered in Settings. */
    static final List<String> CODING = List.copyOf(BUNDLED.keySet());

    private static volatile String family;                   // null = the default of the theme
    private static final Set<String> loaded = new HashSet<>();   // built-in families already registered with JavaFX
    private static Set<String> installed;

    private Fonts() {}

    static void setFamily(String name) {
        family = name == null || name.isBlank() ? null : name;
    }

    static String family() {
        return family;
    }

    /** Registers a built-in font with JavaFX (only when it is needed, so the start of the app stays fast). */
    static synchronized void ensureLoaded(String name) {
        List<String> files = BUNDLED.get(name);
        if (files == null || loaded.contains(name)) {
            return;
        }
        boolean ok = false;
        for (String file : files) {
            try (InputStream in = Fonts.class.getResourceAsStream("fonts/" + file)) {
                if (in != null && Font.loadFont(in, 12) != null) {
                    ok = true;
                }
            } catch (IOException e) {
                // this face is simply missing
            }
        }
        if (ok) {
            loaded.add(name);
        }
    }

    static synchronized void loadAllBundled() {
        for (String name : CODING) {
            ensureLoaded(name);
        }
    }

    static synchronized boolean isInstalled(String name) {
        if (BUNDLED.containsKey(name)) {
            ensureLoaded(name);
            return loaded.contains(name);
        }
        if (installed == null) {
            installed = new HashSet<>(Font.getFamilies());
        }
        return installed.contains(name);
    }

    /** The chosen family if it can be used, otherwise null (then the default font is used). */
    static String usableFamily() {
        String f = family;
        return f != null && isInstalled(f) ? f : null;
    }

    /** CSS for a code area: the chosen family (with fallbacks) and the size. */
    static String style(int px) {
        String f = usableFamily();
        return (f == null ? "" : "-fx-font-family: '" + f + "', 'Consolas', 'Cascadia Mono', monospace; ")
                + "-fx-font-size: " + px + "px;";
    }
}
