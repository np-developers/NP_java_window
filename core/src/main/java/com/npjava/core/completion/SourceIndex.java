package com.npjava.core.completion;

import com.npjava.core.project.JavaLexical;
import com.npjava.core.project.SourceScanner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A lightweight declaration scanner for Java source: classes, interfaces, enums and records with their fields,
 * methods, superclass and package. It is not a full parser; it is robust against comments, strings and bodies.
 */
public final class SourceIndex {

    /** @param type declared type (return type of a method), params = raw parameter list text of a method */
    public record Member(String name, String type, String params, boolean method, boolean isStatic, boolean isPrivate) {}

    public static final class ClassInfo {
        public final String name;
        public final String pkg;
        public final String superName;
        public final String kind;
        public final int open;
        public final int close;
        public final List<Member> members = new ArrayList<>();

        ClassInfo(String name, String pkg, String superName, String kind, int open, int close) {
            this.name = name;
            this.pkg = pkg;
            this.superName = superName;
            this.kind = kind;
            this.open = open;
            this.close = close;
        }

        public String fqn() {
            return pkg.isEmpty() ? name : pkg + "." + name;
        }
    }

    private static final Pattern DECL = Pattern.compile("\\b(class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern EXTENDS = Pattern.compile("\\bextends\\s+([\\w.]+)");
    private static final Pattern CLASSLIKE = Pattern.compile("\\b(?:class|interface|enum|record)\\b");
    private static final Pattern ANNOTATION = Pattern.compile("@[\\w.]+(\\s*\\([^)]*\\))?");
    private static final Set<String> MODIFIERS = Set.of("public", "private", "protected", "static", "final", "abstract",
            "synchronized", "native", "default", "strictfp", "transient", "volatile", "sealed", "non-sealed");

    private static final Map<String, List<ClassInfo>> CACHE = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
        private static final long serialVersionUID = 1L;

        @Override
        protected boolean removeEldestEntry(Map.Entry<String, List<ClassInfo>> eldest) {
            return size() > 200;
        }
    });

    private SourceIndex() {}

    /** Parsed classes of a source text (results are cached per text). */
    public static List<ClassInfo> parse(String source) {
        List<ClassInfo> cached = CACHE.get(source);
        if (cached != null) {
            return cached;
        }
        List<ClassInfo> result = List.copyOf(doParse(source));
        CACHE.put(source, result);
        return result;
    }

    private static List<ClassInfo> doParse(String source) {
        String code = JavaLexical.blank(source);
        String pkg = SourceScanner.packageOf(source).orElse("");
        List<ClassInfo> out = new ArrayList<>();
        Matcher m = DECL.matcher(code);
        while (m.find()) {
            if (m.start() > 0 && code.charAt(m.start() - 1) == '.') {
                continue; // Foo.class
            }
            int open = code.indexOf('{', m.end());
            if (open < 0) {
                continue;
            }
            String header = code.substring(m.end(), open);
            String kind = m.group(1);
            Matcher ex = EXTENDS.matcher(header);
            String sup = ex.find() ? ex.group(1) : null;
            ClassInfo ci = new ClassInfo(m.group(2), pkg, sup, kind, open, matchingBrace(code, open));
            if (kind.equals("record")) {
                parseRecordComponents(header, ci);
            }
            parseMembers(code, ci);
            out.add(ci);
        }
        return out;
    }

    // ------------------------------------------------------------------ members

    private static void parseRecordComponents(String header, ClassInfo ci) {
        int open = header.indexOf('(');
        int close = header.lastIndexOf(')');
        if (open < 0 || close < open) {
            return;
        }
        for (String part : splitTopLevel(header.substring(open + 1, close), ',')) {
            String[] tokens = stripGenerics(ANNOTATION.matcher(part).replaceAll(" ")).trim().split("\\s+");
            if (tokens.length >= 2) {
                ci.members.add(new Member(tokens[tokens.length - 1], tokens[tokens.length - 2], "", true, false, false));
            }
        }
    }

    private static void parseMembers(String code, ClassInfo ci) {
        int i = ci.open + 1;
        int end = ci.close;
        if (ci.kind.equals("enum")) {
            int semi = topLevelIndexOf(code, ';', i, end);
            int constantsEnd = semi < 0 ? end : semi;
            for (String c : splitTopLevel(code.substring(i, constantsEnd), ',')) {
                Matcher id = Pattern.compile("^\\s*(?:@\\w+\\s*)*([A-Za-z_$][\\w$]*)").matcher(c);
                if (id.find()) {
                    ci.members.add(new Member(id.group(1), ci.name, "", false, true, false));
                }
            }
            i = semi < 0 ? end : semi + 1;
        }
        StringBuilder header = new StringBuilder();
        while (i < end) {
            char c = code.charAt(i);
            if (c == '{') {
                int close = matchingBrace(code, i);
                if (header.indexOf("=") >= 0) {
                    header.append(' '); // array initializer / anonymous class inside a field initializer
                } else {
                    handle(header.toString(), true, ci);
                    header.setLength(0);
                }
                i = close + 1;
            } else if (c == ';') {
                handle(header.toString(), false, ci);
                header.setLength(0);
                i++;
            } else {
                header.append(c);
                i++;
            }
        }
    }

    private static void handle(String raw, boolean hasBody, ClassInfo ci) {
        String hdr = ANNOTATION.matcher(raw).replaceAll(" ").trim();
        if (hdr.isEmpty() || CLASSLIKE.matcher(hdr).find()) {
            return;
        }
        int eq = hdr.indexOf('=');
        int paren = hdr.indexOf('(');
        if (paren >= 0 && (eq < 0 || paren < eq)) {
            addMethod(hdr, paren, ci);
        } else if (!hasBody) {
            addFields(hdr, eq, ci);
        }
    }

    private static void addMethod(String hdr, int paren, ClassInfo ci) {
        String[] tokens = stripGenerics(hdr.substring(0, paren)).trim().split("\\s+");
        if (tokens.length == 0 || tokens[0].isEmpty()) {
            return;
        }
        String name = tokens[tokens.length - 1];
        boolean isStatic = false;
        boolean isPrivate = false;
        String type = null;
        for (int k = 0; k < tokens.length - 1; k++) {
            if (tokens[k].equals("static")) {
                isStatic = true;
            } else if (tokens[k].equals("private")) {
                isPrivate = true;
            }
            if (!MODIFIERS.contains(tokens[k])) {
                type = tokens[k];
            }
        }
        if (type == null) {
            return; // constructor
        }
        int depth = 0;
        int close = hdr.length();
        for (int k = paren; k < hdr.length(); k++) {
            if (hdr.charAt(k) == '(') {
                depth++;
            } else if (hdr.charAt(k) == ')' && --depth == 0) {
                close = k;
                break;
            }
        }
        String params = hdr.substring(paren + 1, Math.min(close, hdr.length())).trim().replaceAll("\\s+", " ");
        ci.members.add(new Member(name, type, params, true, isStatic, isPrivate));
    }

    private static void addFields(String hdr, int eq, ClassInfo ci) {
        String part = stripGenerics(eq >= 0 ? hdr.substring(0, eq) : hdr);
        List<String> segments = splitTopLevel(part, ',');
        if (segments.isEmpty()) {
            return;
        }
        String[] first = segments.get(0).trim().split("\\s+");
        boolean isStatic = false;
        boolean isPrivate = false;
        String type = null;
        for (int k = 0; k < first.length - 1; k++) {
            if (first[k].equals("static")) {
                isStatic = true;
            } else if (first[k].equals("private")) {
                isPrivate = true;
            }
            if (!MODIFIERS.contains(first[k])) {
                type = first[k];
            }
        }
        if (type == null) {
            return;
        }
        ci.members.add(new Member(first[first.length - 1].replace("[]", ""), type, "", false, isStatic, isPrivate));
        for (int k = 1; k < segments.size(); k++) {
            String n = segments.get(k).trim().replace("[]", "");
            if (n.matches("[A-Za-z_$][\\w$]*")) {
                ci.members.add(new Member(n, type, "", false, isStatic, isPrivate));
            }
        }
    }

    // ------------------------------------------------------------------ helpers

    private static String stripGenerics(String s) {
        StringBuilder out = new StringBuilder();
        int depth = 0;
        for (char c : s.toCharArray()) {
            if (c == '<') {
                depth++;
            } else if (c == '>' && depth > 0) {
                depth--;
            } else if (depth == 0) {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static List<String> splitTopLevel(String s, char sep) {
        List<String> parts = new ArrayList<>();
        int depth = 0;
        int start = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '(' || c == '{' || c == '[' || c == '<') {
                depth++;
            } else if (c == ')' || c == '}' || c == ']' || c == '>') {
                depth = Math.max(0, depth - 1);
            } else if (c == sep && depth == 0) {
                parts.add(s.substring(start, i));
                start = i + 1;
            }
        }
        parts.add(s.substring(start));
        return parts;
    }

    private static int topLevelIndexOf(String code, char target, int from, int to) {
        int depth = 0;
        for (int i = from; i < to; i++) {
            char c = code.charAt(i);
            if (c == '{' || c == '(') {
                depth++;
            } else if (c == '}' || c == ')') {
                depth--;
            } else if (c == target && depth == 0) {
                return i;
            }
        }
        return -1;
    }

    static int matchingBrace(String code, int open) {
        int depth = 0;
        for (int i = open; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}' && --depth == 0) {
                return i;
            }
        }
        return code.length();
    }
}
