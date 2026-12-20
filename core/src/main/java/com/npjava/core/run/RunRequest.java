package com.npjava.core.run;

import com.npjava.core.build.CompileResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * A request to run a compiled program. It can only be created from a <em>successful</em> {@link CompileResult}
 * (see {@link #forBuild}), which makes running stale class files after a failed compilation impossible by construction.
 */
public final class RunRequest {
    private final List<Path> outputDirs;
    private final String mainClass;
    private final List<Path> classpath;
    private final List<String> jvmArgs;
    private final List<String> programArgs;
    private final Path workingDir;

    private RunRequest(List<Path> outputDirs, String mainClass, List<Path> classpath, List<String> jvmArgs,
                       List<String> programArgs, Path workingDir) {
        this.outputDirs = outputDirs;
        this.mainClass = mainClass;
        this.classpath = classpath;
        this.jvmArgs = jvmArgs;
        this.programArgs = programArgs;
        this.workingDir = workingDir;
    }

    /**
     * @throws IllegalStateException if the build failed, or the main class is not among the compiled output
     */
    public static RunRequest forBuild(CompileResult build, String mainClass, List<Path> extraClasspath,
                                      List<String> jvmArgs, List<String> programArgs, Path workingDir) {
        if (build == null || !build.success()) {
            throw new IllegalStateException("Refusing to run: the build did not succeed.");
        }
        Path classFile = build.outputDir().resolve(mainClass.replace('.', '/') + ".class");
        if (!Files.isRegularFile(classFile)) {
            throw new IllegalStateException("Main class '" + mainClass + "' was not found in the compiled output ("
                    + build.outputDir() + "). Is its source file part of this build?");
        }
        return new RunRequest(List.of(build.outputDir()), mainClass,
                extraClasspath == null ? List.of() : List.copyOf(extraClasspath),
                jvmArgs == null ? List.of() : List.copyOf(jvmArgs),
                programArgs == null ? List.of() : List.copyOf(programArgs), workingDir);
    }

    /**
     * For builds whose class files were written next to their sources (no output directory): {@code classRoots} are the
     * package roots (the folders that contain the top-level package folders). The main class must exist in one of them.
     *
     * @throws IllegalStateException if the build failed, or the main class was not found below any class root
     */
    public static RunRequest forSourceBuild(CompileResult build, String mainClass, List<Path> classRoots,
                                            List<Path> extraClasspath, List<String> programArgs, Path workingDir) {
        if (build == null || !build.success()) {
            throw new IllegalStateException("Refusing to run: the build did not succeed.");
        }
        String rel = mainClass.replace('.', '/') + ".class";
        boolean found = classRoots.stream().anyMatch(r -> Files.isRegularFile(r.resolve(rel)));
        if (!found) {
            throw new IllegalStateException("Main class '" + mainClass + "' was not found next to its source (looked for "
                    + rel + " below " + classRoots + "). Does the folder structure match the package?");
        }
        return new RunRequest(List.copyOf(classRoots), mainClass,
                extraClasspath == null ? List.of() : List.copyOf(extraClasspath), List.of(),
                programArgs == null ? List.of() : List.copyOf(programArgs), workingDir);
    }

    /**
     * Runs an applet in the applet viewer: {@code hostSource} (AppletHost.java) is started as a source-file program and
     * gets the applet class and its source file as arguments. The applet class must exist below one of the class roots.
     *
     * @throws IllegalStateException if the build failed, or the applet class was not found below any class root
     */
    public static RunRequest forApplet(CompileResult build, String appletClass, Path appletSource, Path hostSource,
                                       List<Path> classRoots, List<Path> extraClasspath, Path workingDir) {
        if (build == null || !build.success()) {
            throw new IllegalStateException("Refusing to run: the build did not succeed.");
        }
        String rel = appletClass.replace('.', '/') + ".class";
        boolean found = classRoots.stream().anyMatch(r -> Files.isRegularFile(r.resolve(rel)));
        if (!found) {
            throw new IllegalStateException("Applet class '" + appletClass + "' was not found next to its source (looked for "
                    + rel + " below " + classRoots + "). Does the folder structure match the package?");
        }
        return new RunRequest(List.copyOf(classRoots), hostSource.toString(),
                extraClasspath == null ? List.of() : List.copyOf(extraClasspath), List.of(),
                List.of(appletClass, appletSource.toString()), workingDir);
    }

    public String mainClass() {
        return mainClass;
    }

    public Path workingDir() {
        return workingDir;
    }

    /** The command after the executable: JVM options, classpath, main class, program arguments. */
    List<String> arguments() {
        List<String> args = new ArrayList<>();
        args.add("-Dfile.encoding=UTF-8");
        args.add("-Dstdout.encoding=UTF-8");
        args.add("-Dstderr.encoding=UTF-8");
        args.addAll(jvmArgs);
        List<String> cp = new ArrayList<>();
        outputDirs.forEach(d -> cp.add(d.toString()));
        classpath.forEach(p -> cp.add(p.toString()));
        args.add("-classpath");
        args.add(String.join(java.io.File.pathSeparator, cp));
        args.add(mainClass);
        args.addAll(programArgs);
        return args;
    }
}
