package com.npjava.core.run;

import com.npjava.core.settings.DataDirs;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * The source of the applet viewer ({@code AppletHost.java}, a resource of this module). The JDK runs it directly as a
 * source-file program, so nothing has to be compiled or shipped separately: it is simply written to the data folder.
 */
public final class AppletHostSource {

    private static final String RESOURCE = "AppletHost.java.txt";

    private AppletHostSource() {}

    /** Writes (or refreshes) AppletHost.java in the data folder and returns its path. */
    public static Path install() throws IOException {
        return install(DataDirs.dataDir().resolve("runner"));
    }

    public static Path install(Path dir) throws IOException {
        String text;
        try (InputStream in = AppletHostSource.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IOException("The applet viewer is missing from this installation (" + RESOURCE + ").");
            }
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Files.createDirectories(dir);
        Path target = dir.resolve("AppletHost.java");
        if (!Files.isRegularFile(target) || !Files.readString(target, StandardCharsets.UTF_8).equals(text)) {
            Files.writeString(target, text, StandardCharsets.UTF_8);
        }
        return target;
    }
}
