package com.npjava.core.build;

import java.nio.file.Path;
import java.time.Duration;
import java.util.List;

/**
 * @param command the exact command that was executed (first element is the javac executable)
 */
public record CompileResult(boolean success, int exitCode, List<Diagnostic> diagnostics, String rawOutput,
                            List<String> command, Path outputDir, Duration elapsed) {

    public long errorCount() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.ERROR).count();
    }

    public long warningCount() {
        return diagnostics.stream().filter(d -> d.severity() == Diagnostic.Severity.WARNING).count();
    }
}
