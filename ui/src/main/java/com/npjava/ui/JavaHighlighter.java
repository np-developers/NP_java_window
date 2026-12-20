package com.npjava.ui;

import org.fxmisc.richtext.model.StyleSpans;
import org.fxmisc.richtext.model.StyleSpansBuilder;

import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Regex-based Java syntax highlighting producing CSS style classes (see common.css). */
final class JavaHighlighter {

    static final List<String> KEYWORDS = List.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var",
            "record", "sealed", "permits", "yield", "non-sealed");

    /** Extra completion candidates (the Android app offered the same kind of list). */
    static final List<String> COMMON_NAMES = List.of(
            "Scanner", "System", "out", "err", "in", "println", "print", "printf", "nextInt", "nextLong", "nextFloat",
            "nextDouble", "nextLine", "next", "hasNext", "hasNextInt", "Math", "String", "StringBuilder", "Integer",
            "Long", "Double", "Float", "Boolean", "Character", "Object", "ArrayList", "List", "LinkedList", "HashMap",
            "Map", "HashSet", "Set", "TreeMap", "Arrays", "Collections", "Optional", "Objects", "Random", "Thread",
            "Exception", "RuntimeException", "IllegalArgumentException", "length", "size", "add", "remove", "get",
            "put", "contains", "isEmpty", "equals", "hashCode", "toString", "main", "args");

    /** Control-flow and declaration keywords get their own color (purple in VS Code Dark+). */
    private static final List<String> CONTROL = List.of("if", "else", "for", "while", "do", "switch", "case", "default", "break",
            "continue", "return", "try", "catch", "finally", "throw", "throws", "import", "package", "yield", "assert");

    private static final String CONTROL_RE = "\\b(?:" + String.join("|", CONTROL) + ")\\b";
    private static final String KEYWORD_RE = "\\b(?:" + String.join("|", KEYWORDS.stream()
            .filter(k -> !k.contains("-") && !CONTROL.contains(k)).toList()) + ")\\b";

    // Order matters: comments and literals first so that keywords inside them are not highlighted.
    private static final Pattern PATTERN = Pattern.compile(
            "(?<COMMENT>//[^\\n]*|/\\*[\\s\\S]*?\\*/)"
            + "|(?<TEXTBLOCK>\"\"\"[\\s\\S]*?\"\"\")"
            + "|(?<STRING>\"[^\"\\\\\\n]*(?:\\\\.[^\"\\\\\\n]*)*\")"
            + "|(?<CHAR>'[^'\\\\\\n]*(?:\\\\.[^'\\\\\\n]*)*')"
            + "|(?<ANNOTATION>@[A-Za-z_]\\w*)"
            + "|(?<CONTROL>" + CONTROL_RE + ")"
            + "|(?<KEYWORD>" + KEYWORD_RE + ")"
            + "|(?<NUMBER>\\b(?:0[xX][0-9a-fA-F_]+|0[bB][01_]+|\\d[\\d_]*(?:\\.\\d[\\d_]*)?(?:[eE][+-]?\\d+)?[fFdDlL]?)\\b)"
            + "|(?<CONSTANT>\\b[A-Z][A-Z0-9_]{2,}\\b)"
            + "|(?<TYPE>\\b[A-Z][A-Za-z0-9_]*\\b)"
            + "|(?<METHOD>\\b[a-z_]\\w*(?=\\s*\\())"
            + "|(?<VARIABLE>\\b[a-z_$][\\w$]*\\b)");

    private static final String[] GROUPS = {"COMMENT", "TEXTBLOCK", "STRING", "CHAR", "ANNOTATION", "CONTROL", "KEYWORD", "NUMBER", "CONSTANT", "TYPE", "METHOD", "VARIABLE"};

    private JavaHighlighter() {}

    static StyleSpans<Collection<String>> compute(String text) {
        Matcher m = PATTERN.matcher(text);
        StyleSpansBuilder<Collection<String>> b = new StyleSpansBuilder<>();
        int last = 0;
        while (m.find()) {
            String style = null;
            for (String g : GROUPS) {
                if (m.group(g) != null) {
                    style = g.toLowerCase();
                    break;
                }
            }
            b.add(Collections.emptyList(), m.start() - last);
            b.add(Collections.singleton(style), m.end() - m.start());
            last = m.end();
        }
        b.add(Collections.emptyList(), text.length() - last);
        return b.create();
    }
}
