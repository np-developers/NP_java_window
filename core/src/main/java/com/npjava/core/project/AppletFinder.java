package com.npjava.core.project;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Finds applets: top-level classes that extend {@code java.applet.Applet} or {@code javax.swing.JApplet}. An applet has
 * no main method, so the editor runs it in its applet viewer instead. Comments and string literals are ignored.
 */
public final class AppletFinder {

    private static final Pattern APPLET_CLASS = Pattern.compile(
            "\\bclass\\s+([A-Za-z_$][\\w$]*)\\s+extends\\s+(?:java\\s*\\.\\s*applet\\s*\\.\\s*|javax\\s*\\.\\s*swing\\s*\\.\\s*)?J?Applet\\b");

    private AppletFinder() {}

    public static List<MainClassFinder.Candidate> find(Path file) throws IOException {
        String source = SourceScanner.readSource(file);
        String blanked = JavaLexical.analyze(source).blanked();
        String pkg = SourceScanner.packageOf(source).orElse("");
        List<MainClassFinder.Candidate> out = new ArrayList<>();
        Matcher m = APPLET_CLASS.matcher(blanked);
        while (m.find()) {
            int depth = 0;
            int line = 1;
            for (int i = 0; i < m.start(); i++) {
                char c = blanked.charAt(i);
                if (c == '{') {
                    depth++;
                } else if (c == '}') {
                    depth--;
                } else if (c == '\n') {
                    line++;
                }
            }
            if (depth == 0) {   // top level only
                String name = m.group(1);
                out.add(new MainClassFinder.Candidate(pkg.isEmpty() ? name : pkg + "." + name, file, line));
            }
        }
        return out;
    }

    public static List<MainClassFinder.Candidate> findAll(List<Path> files) throws IOException {
        List<MainClassFinder.Candidate> all = new ArrayList<>();
        for (Path f : files) {
            all.addAll(find(f));
        }
        return all;
    }
}
