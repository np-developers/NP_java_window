package com.npjava.core.jdk;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Resolves the JDK used for compiling and running user programs.
 *
 * <p>Order of resolution (no developer-specific path is ever hardcoded):
 * <ol>
 *   <li>{@code -Dnpjava.jdk=<dir>} explicit override (tests, power users). If set but invalid, fail loudly.</li>
 *   <li>The JDK bundled with the installation: {@code <installDir>/jdk}, where {@code <installDir>} is derived from
 *       the jpackage launcher ({@code jpackage.app-path}) or from the location of the application jars.</li>
 *   <li>Development fallback, only when NOT running from an installed package: {@code JAVA_HOME}, then the JVM
 *       running the IDE.</li>
 * </ol>
 */
public final class JdkLocator {

    public enum Source { OVERRIDE, BUNDLED, DEVELOPMENT, CUSTOM }

    public record Located(JdkInstallation jdk, Source source) {
        public String describe() {
            String s = switch (source) {
                case OVERRIDE -> "override";
                case BUNDLED -> "bundled";
                case DEVELOPMENT -> "development";
                case CUSTOM -> "added";
            };
            return "JDK " + jdk.versionString() + " (" + s + ")";
        }
    }

    private JdkLocator() {}

    /** A JDK folder the user added by hand (JDK menu); it was checked when it was added. */
    public static Located custom(JdkInstallation jdk) {
        return new Located(jdk, Source.CUSTOM);
    }

    public static Located locate() throws JdkNotFoundException {
        return locate(installDirectories(), System.getProperty("jpackage.app-path") == null);
    }

    /** Test seam: resolve bundled JDK relative to the given installation directories. */
    public static Located locate(List<Path> installDirs, boolean allowDevelopmentFallback) throws JdkNotFoundException {
        StringBuilder tried = new StringBuilder();

        String override = System.getProperty("npjava.jdk");
        if (override != null && !override.isBlank()) {
            try {
                return new Located(JdkInstallation.validate(Path.of(override)), Source.OVERRIDE);
            } catch (JdkNotFoundException e) {
                throw new JdkNotFoundException("-Dnpjava.jdk=" + override + " is not a usable JDK: " + e.getMessage());
            }
        }

        for (Path dir : installDirs) {
            Path candidate = dir.resolve("jdk");
            try {
                return new Located(JdkInstallation.validate(candidate), Source.BUNDLED);
            } catch (JdkNotFoundException e) {
                tried.append("\n  - ").append(candidate).append(": ").append(e.getMessage());
            }
        }

        if (allowDevelopmentFallback) {
            List<Path> dev = new ArrayList<>();
            String javaHome = System.getenv("JAVA_HOME");
            if (javaHome != null && !javaHome.isBlank()) {
                dev.add(Path.of(javaHome));
            }
            dev.add(Path.of(System.getProperty("java.home")));
            for (Path candidate : dev) {
                try {
                    return new Located(JdkInstallation.validate(candidate), Source.DEVELOPMENT);
                } catch (JdkNotFoundException e) {
                    tried.append("\n  - ").append(candidate).append(": ").append(e.getMessage());
                }
            }
        }
        throw new JdkNotFoundException("No usable JDK found. The bundled JDK (a folder named 'jdk' next to the "
                + "application launcher) is missing or incomplete. Locations tried:" + tried);
    }

    /** Directories that may be the installation root: where the launcher lives, and the parent of the jar folder. */
    public static List<Path> installDirectories() {
        Set<Path> dirs = new LinkedHashSet<>();
        String appPath = System.getProperty("jpackage.app-path");
        if (appPath != null && !appPath.isBlank()) {
            Path parent = Path.of(appPath).toAbsolutePath().getParent();
            if (parent != null) {
                dirs.add(parent);
            }
        }
        try {
            Path location = Path.of(JdkLocator.class.getProtectionDomain().getCodeSource().getLocation().toURI());
            Path folder = Files.isDirectory(location) ? location : location.getParent();
            if (folder != null) {
                dirs.add(folder.toAbsolutePath());
                if (folder.getParent() != null) {
                    dirs.add(folder.toAbsolutePath().getParent());
                }
            }
        } catch (Exception ignored) {
            // location unavailable (e.g. exotic class loader); other candidates still apply
        }
        return List.copyOf(dirs);
    }
}
