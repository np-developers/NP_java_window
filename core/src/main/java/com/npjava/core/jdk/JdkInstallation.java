package com.npjava.core.jdk;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.IntStream;

/**
 * A validated, full JDK home directory: it must contain both {@code bin/java} and {@code bin/javac}
 * (a JRE-only runtime is rejected) and {@code javac -version} must run successfully.
 */
public record JdkInstallation(Path home, Path javac, Path java, String versionString, int featureVersion,
                              boolean supportsRelease) {

    private static final Pattern VERSION = Pattern.compile("javac\\s+(\\S+)");

    /** @throws JdkNotFoundException with a human-readable reason if {@code home} is not a usable JDK. */
    public static JdkInstallation validate(Path home) throws JdkNotFoundException {
        if (home == null || !Files.isDirectory(home)) {
            throw new JdkNotFoundException("not a directory: " + home);
        }
        Path java = executable(home, "java");
        Path javac = executable(home, "javac");
        if (!Files.isRegularFile(java)) {
            throw new JdkNotFoundException("missing " + java);
        }
        if (!Files.isRegularFile(javac)) {
            throw new JdkNotFoundException("missing " + javac + " (a JRE-only runtime cannot compile; a full JDK is required)");
        }
        String out = runVersion(javac);
        Matcher m = VERSION.matcher(out);
        if (!m.find()) {
            throw new JdkNotFoundException(javac + " -version produced unexpected output: " + out.strip());
        }
        String version = m.group(1);
        boolean ctSym = Files.isRegularFile(home.resolve("lib").resolve("ct.sym"));
        return new JdkInstallation(home.toAbsolutePath().normalize(), javac.toAbsolutePath().normalize(),
                java.toAbsolutePath().normalize(), version, parseFeature(version), ctSym);
    }

    static Path executable(Path home, String name) {
        boolean windows = System.getProperty("os.name", "").toLowerCase().contains("win");
        return home.resolve("bin").resolve(windows ? name + ".exe" : name);
    }

    /** "21.0.5" -> 21, "1.8.0_302" -> 8, "22-ea" -> 22. */
    static int parseFeature(String version) {
        String v = version;
        if (v.startsWith("1.")) {
            v = v.substring(2);
        }
        int end = 0;
        while (end < v.length() && Character.isDigit(v.charAt(end))) {
            end++;
        }
        return end == 0 ? 0 : Integer.parseInt(v.substring(0, end));
    }

    private static String runVersion(Path javac) throws JdkNotFoundException {
        try {
            Process p = new ProcessBuilder(List.of(javac.toString(), "-version")).redirectErrorStream(true).start();
            p.getOutputStream().close();
            byte[] out = p.getInputStream().readAllBytes();
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly();
                throw new JdkNotFoundException(javac + " -version timed out");
            }
            if (p.exitValue() != 0) {
                throw new JdkNotFoundException(javac + " -version failed with exit code " + p.exitValue());
            }
            return new String(out, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new JdkNotFoundException("cannot execute " + javac + ": " + e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new JdkNotFoundException("interrupted while probing " + javac);
        }
    }

    /** Release levels that can be passed to {@code javac --release}. */
    public List<Integer> supportedReleases() {
        if (!supportsRelease || featureVersion < 9) {
            return List.of();
        }
        // javac 9-19 can still target release 7; javac 20 and newer dropped it, so the lowest is 8 there.
        return IntStream.rangeClosed(featureVersion <= 19 ? 7 : 8, featureVersion).boxed().toList();
    }
}
