package com.npjava.core.build;

import java.nio.file.Path;
import java.util.List;

/**
 * @param sources    files passed explicitly to javac (all compiled together)
 * @param sourcePath additional source roots javac may pull referenced classes from ({@code -sourcepath})
 * @param classpath  extra jars/directories ({@code -classpath})
 * @param outputDir  directory for .class files (wiped before every compile), or null to let javac write each .class
 *                   next to its source file (no -d)
 * @param workingDir working directory of the javac process
 * @param release    value for {@code --release} (e.g. 17), or null for the JDK default
 * @param allLints   true for {@code -Xlint:all}, false for deprecation+unchecked warnings only
 * @param classRoot  if set (and outputDir is null): {@code -d classRoot} without wiping it; javac creates the package
 *                   folders below it, so the .java file can stay wherever it is
 * @param noImplicit true for {@code -implicit:none} (no .class for sources that were only pulled in via sourcepath)
 */
public record CompileRequest(List<Path> sources, List<Path> sourcePath, List<Path> classpath, Path outputDir,
                             Path workingDir, Integer release, boolean allLints, Path classRoot, boolean noImplicit) {

    public CompileRequest(List<Path> sources, List<Path> sourcePath, List<Path> classpath, Path outputDir,
                          Path workingDir, Integer release, boolean allLints) {
        this(sources, sourcePath, classpath, outputDir, workingDir, release, allLints, null, false);
    }

    public CompileRequest {
        if (sources == null || sources.isEmpty()) {
            throw new IllegalArgumentException("No source files to compile");
        }
        sources = List.copyOf(sources);
        sourcePath = sourcePath == null ? List.of() : List.copyOf(sourcePath);
        classpath = classpath == null ? List.of() : List.copyOf(classpath);
    }
}
