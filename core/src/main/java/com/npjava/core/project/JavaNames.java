package com.npjava.core.project;

import java.util.Optional;
import java.util.Set;

/** Validation of Java identifiers/qualified names and the new-class template (same template as the Android app). */
public final class JavaNames {

    private static final Set<String> RESERVED = Set.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "_");

    private JavaNames() {}

    public static boolean isValidIdentifier(String s) {
        if (s == null || s.isEmpty() || RESERVED.contains(s) || !Character.isJavaIdentifierStart(s.codePointAt(0))) {
            return false;
        }
        return s.codePoints().allMatch(Character::isJavaIdentifierPart);
    }

    /** @return an error message, or empty if {@code qualified} (e.g. {@code com.example.Main}) is acceptable. */
    public static Optional<String> validateQualifiedName(String qualified) {
        if (qualified == null || qualified.isBlank()) {
            return Optional.of("Name must not be empty.");
        }
        for (String part : qualified.split("\\.", -1)) {
            if (!isValidIdentifier(part)) {
                return Optional.of("'" + part + "' is not a valid Java identifier.");
            }
        }
        return Optional.empty();
    }

    public static String newClassSource(String packageName, String simpleName) {
        StringBuilder sb = new StringBuilder();
        if (packageName != null && !packageName.isEmpty()) {
            sb.append("package ").append(packageName).append(";\n\n");
        }
        sb.append("public class ").append(simpleName).append(" {\n")
                .append("    public static void main(String[] args) {\n")
                .append("        \n")
                .append("    }\n")
                .append("}\n");
        return sb.toString();
    }
}
