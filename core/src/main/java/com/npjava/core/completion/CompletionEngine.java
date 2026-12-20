package com.npjava.core.completion;

import com.npjava.core.project.JavaLexical;
import com.npjava.core.project.SourceScanner;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * VS Code style code completion for Java, without a UI. Given the document text and caret it returns ranked
 * suggestions: snippets, keywords, members of JDK and project types, import statements, and words already used in
 * the file.
 *
 * <p>Class names are only suggested when the class can really be used at that place: classes of the same package,
 * classes the file imports (single import or {@code pkg.*}), {@code java.lang}, and a short list of common JDK
 * classes (Scanner, List, ArrayList ...) that get their import added automatically. Classes of other packages of the
 * opened folder, and the thousands of other JDK classes, are NOT suggested until they are imported (the
 * {@code import ...} line itself does complete them). {@link #apply} turns an accepted item into text edits.
 */
public final class CompletionEngine {

    public enum Kind { METHOD, FIELD, CLASS, KEYWORD, SNIPPET, WORD, PACKAGE }

    /**
     * @param label     what is shown and matched
     * @param insert    text inserted; {@code $0} marks where the caret ends up
     * @param importFqn class to import if it is not imported yet, or null
     * @param retrigger true if completion should open again right after accepting (package names)
     */
    public record Item(String label, String insert, String detail, Kind kind, String importFqn, boolean retrigger) {}

    /** @param replaceStart offset where the typed prefix starts (the text from there to the caret is replaced) */
    public record Result(int replaceStart, List<Item> items) {
        static final Result NONE = new Result(0, List.of());
    }

    public record Edit(int from, int to, String text) {}

    /** Edits in descending offset order (apply them one after another), and the caret offset in the final text. */
    public record Applied(List<Edit> edits, int newCaret) {}

    private record Snippet(String prefix, String body, String description, String importFqn) {
        Snippet(String prefix, String body, String description) {
            this(prefix, body, description, null);
        }
    }

    private static final List<Snippet> SNIPPETS = List.of(
            new Snippet("sop", "System.out.println(\"$0\");", "System.out.println(\"\")"),
            new Snippet("sout", "System.out.println($0);", "System.out.println"),
            new Snippet("sysout", "System.out.println($0);", "System.out.println"),
            new Snippet("syso", "System.out.println($0);", "System.out.println"),
            new Snippet("soutp", "System.out.print($0);", "System.out.print"),
            new Snippet("serr", "System.err.println($0);", "System.err.println"),
            new Snippet("psvm", "public static void main(String[] args) {\n    $0\n}", "main method"),
            new Snippet("main", "public static void main(String[] args) {\n    $0\n}", "main method"),
            new Snippet("fori", "for (int i = 0; i < $0; i++) {\n    \n}", "for loop"),
            new Snippet("forr", "for (int i = $0; i >= 0; i--) {\n    \n}", "reverse for loop"),
            new Snippet("foreach", "for (var item : $0) {\n    \n}", "for-each loop"),
            new Snippet("iter", "for (var item : $0) {\n    \n}", "for-each loop"),
            new Snippet("if", "if ($0) {\n    \n}", "if statement"),
            new Snippet("ifelse", "if ($0) {\n    \n} else {\n    \n}", "if / else"),
            new Snippet("ifn", "if ($0 == null) {\n    \n}", "if null"),
            new Snippet("inn", "if ($0 != null) {\n    \n}", "if not null"),
            new Snippet("while", "while ($0) {\n    \n}", "while loop"),
            new Snippet("dowhile", "do {\n    $0\n} while (true);", "do / while loop"),
            new Snippet("try", "try {\n    $0\n} catch (Exception e) {\n    e.printStackTrace();\n}", "try / catch"),
            new Snippet("tryf", "try {\n    $0\n} catch (Exception e) {\n    e.printStackTrace();\n} finally {\n    \n}", "try / catch / finally"),
            new Snippet("switch", "switch ($0) {\n    case 1:\n        break;\n    default:\n        break;\n}", "switch statement"),
            new Snippet("scanner", "Scanner sc = new Scanner(System.in);$0", "Scanner on System.in", "java.util.Scanner"),
            new Snippet("sc", "Scanner sc = new Scanner(System.in);$0", "Scanner on System.in", "java.util.Scanner"),
            new Snippet("thread", "new Thread(() -> {\n    $0\n}).start();", "start a thread"),
            new Snippet("tostring", "@Override\npublic String toString() {\n    return $0;\n}", "toString method"));

    static final List<String> KEYWORDS = List.of(
            "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class", "const", "continue",
            "default", "do", "double", "else", "enum", "extends", "final", "finally", "float", "for", "goto", "if",
            "implements", "import", "instanceof", "int", "interface", "long", "native", "new", "package", "private",
            "protected", "public", "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
            "throw", "throws", "transient", "try", "void", "volatile", "while", "true", "false", "null", "var",
            "record", "sealed", "permits", "yield");

    private static final Set<String> KEYWORD_SET = Set.copyOf(KEYWORDS);
    private static final Set<String> HIDDEN_METHODS = Set.of("wait", "notify", "notifyAll", "getClass");
    private static final Pattern IDENT = Pattern.compile("[A-Za-z_$][\\w$]*");
    private static final Pattern IMPORT_CTX = Pattern.compile("^\\s*import\\s+(?:static\\s+)?([\\w.]*)$");
    private static final Pattern DECL = Pattern.compile("\\b(?:class|interface|enum|record)\\s+([A-Za-z_$][\\w$]*)");
    private static final Pattern IMPORT_DECL = Pattern.compile("(?m)^[ \\t]*import\\s+(static\\s+)?([\\w.]+?)(\\.\\*)?\\s*;");
    private static final Pattern IMPORT_LINE = Pattern.compile("(?m)^[ \\t]*import\\s+[^;\\n]*;");
    private static final Pattern PACKAGE_LINE = Pattern.compile("(?m)^[ \\t]*package\\s+[\\w.]+\\s*;");
    private static final int MAX_ITEMS = 40;
    private static final Map<String, List<Item>> MEMBER_CACHE = new ConcurrentHashMap<>();

    private CompletionEngine() {}

    // ------------------------------------------------------------------ public API

    /** @param manual true when the user pressed Ctrl+Space (suggest even with an empty prefix) */
    public static Result complete(String text, int caret, boolean manual) {
        return complete(text, caret, manual, List.of());
    }

    /**
     * @param otherSources texts of the other .java files of the project, so classes and methods defined there
     *                     are suggested too
     */
    public static Result complete(String text, int caret, boolean manual, List<String> otherSources) {
        try {
            return doComplete(text, Math.max(0, Math.min(caret, text.length())), manual, otherSources);
        } catch (RuntimeException e) {
            return Result.NONE;
        }
    }

    /** The snippet whose abbreviation is exactly {@code word} (e.g. "sout", "psvm"), for expanding it with Tab. */
    public static java.util.Optional<Item> snippetFor(String word) {
        for (Snippet s : SNIPPETS) {
            if (s.prefix().equals(word)) {
                return java.util.Optional.of(new Item(s.prefix(), s.body(), s.description(), Kind.SNIPPET, s.importFqn(), false));
            }
        }
        return java.util.Optional.empty();
    }

    /** Switches the class suggestions to the complete public API of a JDK (see {@link JdkIndex}). */
    public static void installJdkIndex(List<JdkIndex.Entry> entries) {
        if (!entries.isEmpty()) {
            JdkClasses.install(entries);
        }
    }

    public static Applied apply(String text, int caret, int replaceStart, Item item) {
        int lineStart = text.lastIndexOf('\n', Math.max(0, replaceStart) - 1) + 1;
        int i = lineStart;
        while (i < text.length() && (text.charAt(i) == ' ' || text.charAt(i) == '\t')) {
            i++;
        }
        String indent = text.substring(lineStart, Math.min(i, replaceStart));

        StringBuilder out = new StringBuilder();
        int caretOffset = -1;
        String body = item.insert().replace("$0", "\u0000");
        for (char ch : body.toCharArray()) {
            if (ch == '\u0000') {
                caretOffset = out.length();
            } else {
                out.append(ch);
                if (ch == '\n') {
                    out.append(indent);
                }
            }
        }
        if (caretOffset < 0) {
            caretOffset = out.length();
        }
        List<Edit> edits = new ArrayList<>();
        edits.add(new Edit(replaceStart, caret, out.toString()));
        int newCaret = replaceStart + caretOffset;
        if (item.importFqn() != null && !hasImport(text, item.importFqn())) {
            Edit imp = importEdit(text, item.importFqn());
            edits.add(imp);
            if (imp.from() <= replaceStart) {
                newCaret += imp.text().length();
            }
        }
        edits.sort(Comparator.comparingInt(Edit::from).reversed());
        return new Applied(edits, newCaret);
    }

    // ------------------------------------------------------------------ contexts

    private static Result doComplete(String text, int caret, boolean manual, List<String> others) {
        if (inCommentOrString(text, caret)) {
            return Result.NONE;
        }
        Model model = new Model(text, caret, others);
        int start = caret;
        while (start > 0 && Character.isJavaIdentifierPart(text.charAt(start - 1))) {
            start--;
        }
        String prefix = text.substring(start, caret);

        int lineStart = text.lastIndexOf('\n', caret - 1) + 1;
        Matcher im = IMPORT_CTX.matcher(text.substring(lineStart, caret));
        if (im.matches()) {
            return importCompletions(im.group(1), caret, model);
        }
        if (start > 0 && text.charAt(start - 1) == '.') {
            return memberCompletions(text, start, prefix, model);
        }
        if (prefix.isEmpty() && !manual) {
            return Result.NONE;
        }
        return generalCompletions(text, start, prefix, model);
    }

    private static boolean inCommentOrString(String text, int caret) {
        if (caret <= 0) {
            return false;
        }
        String blank = JavaLexical.blank(text.substring(0, caret));
        char original = text.charAt(caret - 1);
        return blank.charAt(caret - 1) != original && !Character.isWhitespace(original);
    }

    // ------------------------------------------------------------------ import statements

    private static Result importCompletions(String typed, int caret, Model model) {
        String tl = typed.toLowerCase();
        Set<String> seen = new java.util.HashSet<>();
        List<Item> packages = new ArrayList<>();
        List<Item> classes = new ArrayList<>();
        // classes of the opened folder that live in another package (same package needs no import)
        List<SourceIndex.ClassInfo> projectClasses = new ArrayList<>();
        for (SourceIndex.ClassInfo ci : model.classes) {
            if (!ci.pkg.isEmpty() && !ci.pkg.equals(model.currentPkg)) {
                projectClasses.add(ci);
            }
        }
        for (SourceIndex.ClassInfo ci : projectClasses) {
            String pl = ci.pkg.toLowerCase();
            if (pl.startsWith(tl) && !pl.equals(tl) && seen.add("p:" + ci.pkg)) {
                packages.add(new Item(ci.pkg, ci.pkg + ".", "package", Kind.PACKAGE, null, true));
            }
        }
        for (String pkg : JdkClasses.get().packages()) {
            String pl = pkg.toLowerCase();
            if (pl.startsWith(tl) && !pl.equals(tl) && seen.add("p:" + pkg)) {
                packages.add(new Item(pkg, pkg + ".", "package", Kind.PACKAGE, null, true));
            }
        }
        if (typed.contains(".")) {
            for (SourceIndex.ClassInfo ci : projectClasses) {
                if (ci.fqn().toLowerCase().startsWith(tl) && seen.add("c:" + ci.fqn())) {
                    classes.add(new Item(ci.fqn(), ci.fqn() + ";", ci.kind, Kind.CLASS, null, false));
                }
            }
            for (String fqn : JdkClasses.get().allFqns()) {
                if (fqn.toLowerCase().startsWith(tl) && seen.add("c:" + fqn)) {
                    classes.add(new Item(fqn, fqn + ";", "class", Kind.CLASS, null, false));
                }
            }
        } else if (!typed.isEmpty()) {
            for (SourceIndex.ClassInfo ci : projectClasses) {
                if (ci.name.toLowerCase().startsWith(tl) && seen.add("c:" + ci.fqn())) {
                    classes.add(new Item(ci.fqn(), ci.fqn() + ";", ci.kind, Kind.CLASS, null, false));
                }
            }
            for (Map.Entry<String, String> e : JdkClasses.simpleToFqn().entrySet()) {
                if (e.getKey().toLowerCase().startsWith(tl) && seen.add("c:" + e.getValue())) {
                    classes.add(new Item(e.getValue(), e.getValue() + ";", "class", Kind.CLASS, null, false));
                }
            }
        }
        List<Item> all = new ArrayList<>(packages);
        all.addAll(classes);
        if (all.size() > MAX_ITEMS) {
            all = new ArrayList<>(all.subList(0, MAX_ITEMS));
        }
        return all.isEmpty() ? Result.NONE : new Result(caret - typed.length(), all);
    }

    // ------------------------------------------------------------------ general words

    /** @param pop 0 for the commonly used (curated) JDK classes, 1 for the rest: only breaks ties between equal matches */
    private record Scored(Item item, int tier, int pop) {
        Scored(Item item, int tier) {
            this(item, tier, 0);
        }
    }

    private static Result generalCompletions(String text, int start, String prefix, Model model) {
        String code = JavaLexical.blank(text);
        Set<String> declared = new java.util.HashSet<>();
        Matcher dm = DECL.matcher(code);
        while (dm.find()) {
            declared.add(dm.group(1));
        }
        Map<String, Scored> best = new LinkedHashMap<>();

        for (Snippet s : SNIPPETS) {
            int t = score(s.prefix(), prefix);
            if (t >= 0) {
                best.put("snippet:" + s.prefix(), new Scored(new Item(s.prefix(), s.body(), s.description(), Kind.SNIPPET, s.importFqn(), false), t));
            }
        }
        for (Item mi : enclosingMembers(model)) {
            int t = score(mi.label(), prefix);
            if (t >= 0 && !mi.label().equals(prefix)) {
                best.putIfAbsent(mi.label(), new Scored(mi, t));
            }
        }
        // classes of the project: only those usable here (same package, or imported); no automatic import is added
        for (SourceIndex.ClassInfo ci : model.classes) {
            int t = score(ci.name, prefix);
            if (t >= 0 && !ci.name.equals(prefix) && model.usable(ci)) {
                best.putIfAbsent(ci.name, new Scored(new Item(ci.name, ci.name, ci.kind + (ci.pkg.isEmpty() ? "" : "  " + ci.pkg),
                        Kind.CLASS, null, false), t));
            }
        }
        for (String k : KEYWORDS) {
            int t = score(k, prefix);
            if (t >= 0 && !k.equals(prefix)) {
                best.putIfAbsent(k, new Scored(new Item(k, k, "keyword", Kind.KEYWORD, null, false), t));
            }
        }
        // JDK classes: the ones this file imports, java.lang, and the short list of common classes (import added on accept)
        for (JdkCandidate c : jdkCandidates(model)) {
            String name = c.name();
            int t = score(name, prefix);
            if (t >= 0 && !name.equals(prefix) && !declared.contains(name) && !KEYWORD_SET.contains(name)) {
                best.putIfAbsent(name, new Scored(jdkClassItem(name, c.fqn(), c.addImport()), t, c.common() ? 0 : 1));
            }
        }
        // Words already used in the file, but only names that can be written at the caret as they are: not the parts of
        // import / package lines, not names that are only ever used after a dot (t.start(), out.println(): those
        // belong to another object), not names that appear only after the caret (not declared yet), and not names of
        // local variables of other methods or blocks (the name must occur in a block that encloses the caret).
        String wordCode = withoutImportsAndPackage(code);
        Set<Integer> caretBlocks = new java.util.HashSet<>();
        int[] blockOf = blockMap(wordCode, start, caretBlocks);
        Matcher wm = IDENT.matcher(wordCode);
        while (wm.find()) {
            String w = wm.group();
            int at = wm.start();
            if (at >= start || KEYWORD_SET.contains(w) || w.equals(prefix) || afterDot(wordCode, at)) {
                continue;
            }
            if (blockOf[at] >= 0 && !caretBlocks.contains(blockOf[at])) {
                continue;
            }
            int t = score(w, prefix);
            if (t >= 0) {
                best.putIfAbsent(w, new Scored(new Item(w, w, "word", Kind.WORD, null, false), t));
            }
        }
        return rank(best.values().stream().toList(), start);
    }

    /** The code with every import and package line replaced by spaces (same length, so offsets stay valid). */
    private static String withoutImportsAndPackage(String code) {
        StringBuilder sb = new StringBuilder(code);
        for (Pattern p : new Pattern[] {IMPORT_LINE, PACKAGE_LINE}) {
            Matcher m = p.matcher(code);
            while (m.find()) {
                for (int i = m.start(); i < m.end(); i++) {
                    if (sb.charAt(i) != '\n') {
                        sb.setCharAt(i, ' ');
                    }
                }
            }
        }
        return sb.toString();
    }

    /** For every offset, the offset of the innermost "{" around it (-1 outside all braces); fills {@code atCaret} with the blocks open at {@code caretPos}. */
    private static int[] blockMap(String code, int caretPos, Set<Integer> atCaret) {
        int[] inner = new int[code.length() + 1];
        java.util.ArrayDeque<Integer> open = new java.util.ArrayDeque<>();
        for (int i = 0; i < code.length(); i++) {
            if (i == caretPos) {
                atCaret.addAll(open);
            }
            inner[i] = open.isEmpty() ? -1 : open.peek();
            char c = code.charAt(i);
            if (c == '{') {
                open.push(i);
            } else if (c == '}' && !open.isEmpty()) {
                open.pop();
            }
        }
        if (caretPos >= code.length()) {
            atCaret.addAll(open);
        }
        inner[code.length()] = open.isEmpty() ? -1 : open.peek();
        return inner;
    }

    /** True if the identifier at {@code at} is written after a dot (a member of something else); "..." (varargs) does not count. */
    private static boolean afterDot(String code, int at) {
        int j = at - 1;
        while (j >= 0 && Character.isWhitespace(code.charAt(j))) {
            j--;
        }
        return j >= 0 && code.charAt(j) == '.' && !(j > 0 && code.charAt(j - 1) == '.');
    }

    /** @param addImport true if accepting the suggestion must add the import (class not imported yet) */
    private record JdkCandidate(String name, String fqn, boolean addImport, boolean common) {}

    /** The JDK classes that may be suggested for this file; the first source of a simple name wins. */
    private static Collection<JdkCandidate> jdkCandidates(Model model) {
        JdkClasses.Snapshot jdk = JdkClasses.get();
        Map<String, JdkCandidate> out = new LinkedHashMap<>();
        // 1. imported one by one (import java.sql.Date;)  -> exactly that class
        for (String fqn : model.imports) {
            String name = fqn.substring(fqn.lastIndexOf('.') + 1);
            out.putIfAbsent(name, new JdkCandidate(name, fqn, false, true));
        }
        // 2. imported as a package (import java.util.*;)  -> every class of that package
        if (!model.wildcards.isEmpty()) {
            for (String fqn : jdk.allFqns()) {
                if (model.wildcards.contains(JdkClasses.packageOf(fqn))) {
                    String name = fqn.substring(fqn.lastIndexOf('.') + 1);
                    out.putIfAbsent(name, new JdkCandidate(name, fqn, false, true));
                }
            }
        }
        // 3. java.lang (needs no import) and the curated common classes (import is added automatically)
        for (Map.Entry<String, String> e : jdk.simpleToFqn().entrySet()) {
            String name = e.getKey();
            String fqn = e.getValue();
            boolean lang = JdkClasses.packageOf(fqn).equals("java.lang");
            if (lang || jdk.curated().contains(name)) {
                out.putIfAbsent(name, new JdkCandidate(name, fqn, !lang, true));
            }
        }
        return out.values();
    }

    private static Item jdkClassItem(String name, String fqn, boolean addImport) {
        String pkg = JdkClasses.packageOf(fqn);
        String imp = addImport && !pkg.equals("java.lang") ? fqn : null;
        String kind = JdkClasses.kindOf(fqn);
        return new Item(name, name, ("class".equals(kind) ? "" : kind + "  ") + pkg, Kind.CLASS, imp, false);
    }

    // ------------------------------------------------------------------ project model

    /** Classes of the current file and the other project files, plus the class around the caret. */
    private static final class Model {
        final List<SourceIndex.ClassInfo> classes = new ArrayList<>();
        /** the classes written in the current file */
        final List<SourceIndex.ClassInfo> own;
        final SourceIndex.ClassInfo current;
        final String currentPkg;
        /** single-type imports (java.util.Scanner) and package imports (java.util for {@code java.util.*}) of this file */
        final Set<String> imports = new java.util.LinkedHashSet<>();
        final Set<String> wildcards = new java.util.LinkedHashSet<>();

        Model(String text, int caret, List<String> others) {
            own = SourceIndex.parse(text);
            classes.addAll(own);
            for (String other : others) {
                if (other != text) {
                    classes.addAll(SourceIndex.parse(other));
                }
            }
            SourceIndex.ClassInfo best = null;
            for (SourceIndex.ClassInfo c : own) {
                if (c.open < caret && caret <= c.close && (best == null || c.open > best.open)) {
                    best = c;
                }
            }
            current = best;
            currentPkg = SourceScanner.packageOf(text).orElse("");
            Matcher im = IMPORT_DECL.matcher(JavaLexical.blank(text));
            while (im.find()) {
                if (im.group(1) == null) {   // static imports bring in members, not class names
                    (im.group(3) != null ? wildcards : imports).add(im.group(2));
                }
            }
        }

        /**
         * True if the simple name of this project class may be suggested in the current file: it is written in this
         * very file, or it belongs to a package (the other file has a package statement) that this file is in or
         * imports. A class of another file without a package statement is never suggested, even if that file lies
         * in the same folder.
         */
        boolean usable(SourceIndex.ClassInfo c) {
            if (own.contains(c)) {
                return true;
            }
            if (c.pkg.isEmpty()) {
                return false;
            }
            return c.pkg.equals(currentPkg) || imports.contains(c.fqn()) || wildcards.contains(c.pkg);
        }

        SourceIndex.ClassInfo find(String simple) {
            SourceIndex.ClassInfo fallback = null;
            for (SourceIndex.ClassInfo c : classes) {
                if (c.name.equals(simple)) {
                    if (c.pkg.equals(currentPkg)) {
                        return c;
                    }
                    if (fallback == null) {
                        fallback = c;
                    }
                }
            }
            return fallback;
        }

        /** The class itself first, then its superclasses that are known (user classes). */
        List<SourceIndex.ClassInfo> hierarchy(SourceIndex.ClassInfo ci) {
            List<SourceIndex.ClassInfo> out = new ArrayList<>();
            SourceIndex.ClassInfo c = ci;
            while (c != null && !out.contains(c) && out.size() < 20) {
                out.add(c);
                c = c.superName == null ? null : find(c.superName.substring(c.superName.lastIndexOf('.') + 1));
            }
            return out;
        }

        Class<?> jdkSuper(SourceIndex.ClassInfo ci) {
            List<SourceIndex.ClassInfo> h = hierarchy(ci);
            SourceIndex.ClassInfo top = h.get(h.size() - 1);
            if (top.superName == null) {
                return null;
            }
            return load(JdkClasses.simpleToFqn().get(top.superName.substring(top.superName.lastIndexOf('.') + 1)));
        }
    }

    /** @param user a class defined in the project, or null; @param jdk a JDK class, or null */
    private record TypeRef(SourceIndex.ClassInfo user, Class<?> jdk, boolean statics) {}

    private static List<Item> enclosingMembers(Model model) {
        List<Item> items = new ArrayList<>();
        if (model.current == null) {
            return items;
        }
        for (SourceIndex.ClassInfo c : model.hierarchy(model.current)) {
            for (SourceIndex.Member m : c.members) {
                if (!m.isPrivate() || c == model.current) {
                    items.add(memberItem(m, c.name));
                }
            }
        }
        // members inherited from a JDK class the class really extends (class A extends Thread: start(), run() ...).
        // A class that does not extend it gets none of them.
        Class<?> sup = model.jdkSuper(model.current);
        if (sup != null) {
            for (boolean statics : new boolean[] {false, true}) {
                for (Item j : jdkMembers(sup, statics)) {
                    if (items.stream().noneMatch(x -> x.label().equals(j.label()))) {
                        items.add(j);
                    }
                }
            }
        }
        return items;
    }

    private static Item memberItem(SourceIndex.Member m, String owner) {
        if (m.method()) {
            String detail = m.type() + " (" + m.params() + ")  " + owner;
            return new Item(m.name(), m.name() + (m.params().isBlank() ? "()" : "($0)"), detail, Kind.METHOD, null, false);
        }
        return new Item(m.name(), m.name(), m.type() + "  " + owner, Kind.FIELD, null, false);
    }

    // ------------------------------------------------------------------ members after a dot

    private static Result memberCompletions(String text, int start, String prefix, Model model) {
        TypeRef type = resolveExpression(text, start - 1, model);
        if (type == null) {
            return Result.NONE;
        }
        List<Scored> scored = new ArrayList<>();
        for (Item item : membersOf(type, model)) {
            int t = score(item.label(), prefix);
            if (t >= 0) {
                scored.add(new Scored(item, t));
            }
        }
        return rank(scored, start);
    }

    private record Segment(String name, boolean call) {}

    /** Resolves the expression before the dot at {@code dot}: a.b.c, a.b().c, this.x, new Foo(), Type. */
    private static TypeRef resolveExpression(String text, int dot, Model model) {
        List<Segment> segments = new ArrayList<>();
        int i = dot;
        while (true) {
            int j = i;
            boolean call = false;
            if (j > 0 && text.charAt(j - 1) == ')') {
                int depth = 0;
                int k = j - 1;
                for (; k >= 0; k--) {
                    char c = text.charAt(k);
                    if (c == ')') {
                        depth++;
                    } else if (c == '(' && --depth == 0) {
                        break;
                    }
                }
                if (k < 0) {
                    return null;
                }
                j = k;
                call = true;
            } else if (j > 0 && (text.charAt(j - 1) == ']' || text.charAt(j - 1) == '"')) {
                return null;
            }
            int k = j;
            while (k > 0 && Character.isJavaIdentifierPart(text.charAt(k - 1))) {
                k--;
            }
            if (k == j) {
                return null;
            }
            segments.add(0, new Segment(text.substring(k, j), call));
            i = k;
            if (k > 0 && text.charAt(k - 1) == '.') {
                i = k - 1;
            } else {
                break;
            }
        }
        boolean afterNew = text.substring(0, i).stripTrailing().endsWith("new")
                && Character.isWhitespace(text.charAt(Math.max(0, i - 1)));

        Segment first = segments.get(0);
        TypeRef current;
        String code = JavaLexical.blank(text.substring(0, Math.min(dot, text.length())));
        if (afterNew && first.call()) {
            current = typeFromName(first.name(), model, false);
        } else if (first.name().equals("this")) {
            current = model.current == null ? null : new TypeRef(model.current, null, false);
        } else if (first.call()) {
            current = model.current == null ? null : memberType(new TypeRef(model.current, null, false), first.name(), true, model);
        } else if (Character.isUpperCase(first.name().charAt(0)) && typeFromName(first.name(), model, true) != null) {
            current = typeFromName(first.name(), model, true);
        } else {
            current = typeFromName(variableType(first.name(), code), model, false);
            if (current == null && model.current != null) {
                current = memberType(new TypeRef(model.current, null, false), first.name(), false, model);
            }
        }
        for (int s = 1; s < segments.size() && current != null; s++) {
            current = memberType(current, segments.get(s).name(), segments.get(s).call(), model);
        }
        return current;
    }

    private static String variableType(String name, String code) {
        String quoted = Pattern.quote(name);
        Pattern typed = Pattern.compile("(?:^|[\\s(,;{}])(?:final\\s+)?([A-Za-z_$][\\w.]*)(<[^;=()]*>)?(\\s*\\[\\s*\\])*\\s+" + quoted + "\\s*(?:[=;,):]|$)", Pattern.MULTILINE);
        Pattern viaVar = Pattern.compile("\\bvar\\s+" + quoted + "\\s*=\\s*new\\s+([A-Za-z_$][\\w]*)");
        String found = null;
        Matcher m = typed.matcher(code);
        while (m.find()) {
            String t = m.group(1);
            if (m.group(3) != null || KEYWORD_SET.contains(t) && !t.equals("var")) {
                found = ""; // arrays and primitives are not resolved
            } else if (!t.equals("var") && !t.equals("return") && !t.equals("new") && !t.equals("else")) {
                found = t;
            }
        }
        Matcher v = viaVar.matcher(code);
        while (v.find()) {
            found = v.group(1);
        }
        return found;
    }

    /** @param statics true when the name denotes the type itself (Foo.), false for an instance of it */
    private static TypeRef typeFromName(String name, Model model, boolean statics) {
        if (name == null || name.isEmpty() || name.contains("[")) {
            return null;
        }
        String n = name;
        int lt = n.indexOf('<');
        if (lt >= 0) {
            n = n.substring(0, lt);
        }
        n = n.substring(n.lastIndexOf('.') + 1).strip();
        if (n.isEmpty() || n.equals("var") || KEYWORD_SET.contains(n)) {
            return null;
        }
        SourceIndex.ClassInfo user = model.find(n);
        if (user != null) {
            return new TypeRef(user, null, statics);
        }
        Class<?> jdk = load(JdkClasses.simpleToFqn().get(n));
        return jdk == null ? null : new TypeRef(null, jdk, statics);
    }

    /** Type of a field (call=false) or the return type of a method (call=true) of {@code owner}. */
    private static TypeRef memberType(TypeRef owner, String name, boolean call, Model model) {
        if (owner.user() != null) {
            for (SourceIndex.ClassInfo c : model.hierarchy(owner.user())) {
                for (SourceIndex.Member m : c.members) {
                    if (m.name().equals(name) && m.method() == call) {
                        return typeFromName(m.type(), model, false);
                    }
                }
            }
            Class<?> sup = model.jdkSuper(owner.user());
            return sup == null ? null : memberType(new TypeRef(null, sup, false), name, call, model);
        }
        try {
            Class<?> result = null;
            if (call) {
                for (Method m : owner.jdk().getMethods()) {
                    if (m.getName().equals(name)) {
                        result = m.getReturnType();
                        break;
                    }
                }
            } else {
                result = owner.jdk().getField(name).getType();
            }
            if (result == null || result.isPrimitive() || result.isArray()) {
                return null;
            }
            return new TypeRef(null, result, false);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return null;
        }
    }

    private static Class<?> load(String fqn) {
        if (fqn == null) {
            return null;
        }
        try {
            return Class.forName(fqn, false, CompletionEngine.class.getClassLoader());
        } catch (Throwable t) {
            return null;
        }
    }

    private static List<Item> membersOf(TypeRef type, Model model) {
        if (type.jdk() != null) {
            return jdkMembers(type.jdk(), type.statics());
        }
        SourceIndex.ClassInfo ci = type.user();
        Map<String, List<SourceIndex.Member>> byName = new java.util.TreeMap<>();
        Map<String, String> owners = new java.util.HashMap<>();
        for (SourceIndex.ClassInfo c : model.hierarchy(ci)) {
            for (SourceIndex.Member m : c.members) {
                boolean visible = !m.isPrivate() || c == model.current;
                boolean kindMatches = ci.kind.equals("enum") && c == ci && m.type().equals(ci.name) && !m.method()
                        ? type.statics() : m.isStatic() == type.statics();
                if (visible && kindMatches) {
                    byName.computeIfAbsent(m.name() + (m.method() ? "()" : ""), k -> new ArrayList<>()).add(m);
                    owners.putIfAbsent(m.name() + (m.method() ? "()" : ""), c.name);
                }
            }
        }
        List<Item> items = new ArrayList<>();
        for (Map.Entry<String, List<SourceIndex.Member>> e : byName.entrySet()) {
            SourceIndex.Member first = e.getValue().get(0);
            Item item = memberItem(first, owners.get(e.getKey()));
            if (e.getValue().size() > 1) {
                item = new Item(item.label(), first.params().isBlank() && e.getValue().stream().noneMatch(x -> !x.params().isBlank())
                        ? item.insert() : first.name() + "($0)", item.detail() + "  +" + (e.getValue().size() - 1), item.kind(), null, false);
            }
            items.add(item);
        }
        Class<?> sup = model.jdkSuper(ci);
        if (sup != null) {
            for (Item j : jdkMembers(sup, type.statics())) {
                if (items.stream().noneMatch(x -> x.label().equals(j.label()))) {
                    items.add(j);
                }
            }
        }
        return items;
    }

    private static List<Item> jdkMembers(Class<?> cls, boolean statics) {
        return MEMBER_CACHE.computeIfAbsent(cls.getName() + (statics ? "#s" : "#i"), k -> buildMembers(cls, statics));
    }

    private static List<Item> buildMembers(Class<?> cls, boolean statics) {
        Map<String, List<Method>> methods = new TreeMap<>();
        for (Method m : cls.getMethods()) {
            if (m.isSynthetic() || Modifier.isStatic(m.getModifiers()) != statics || HIDDEN_METHODS.contains(m.getName())) {
                continue;
            }
            methods.computeIfAbsent(m.getName(), n -> new ArrayList<>()).add(m);
        }
        List<Item> items = new ArrayList<>();
        for (Field f : cls.getFields()) {
            if (Modifier.isStatic(f.getModifiers()) == statics) {
                items.add(new Item(f.getName(), f.getName(), f.getType().getSimpleName(), Kind.FIELD, null, false));
            }
        }
        for (Map.Entry<String, List<Method>> e : methods.entrySet()) {
            List<Method> overloads = e.getValue();
            Method shortest = overloads.stream().min(Comparator.comparingInt(Method::getParameterCount)).orElseThrow();
            boolean anyParams = overloads.stream().anyMatch(m -> m.getParameterCount() > 0);
            StringBuilder params = new StringBuilder();
            for (Class<?> p : shortest.getParameterTypes()) {
                if (params.length() > 0) {
                    params.append(", ");
                }
                params.append(p.getSimpleName());
            }
            String detail = shortest.getReturnType().getSimpleName() + " (" + params + ")"
                    + (overloads.size() > 1 ? "  +" + (overloads.size() - 1) + " overloads" : "");
            items.add(new Item(e.getKey(), e.getKey() + (anyParams ? "($0)" : "()"), detail, Kind.METHOD, null, false));
        }
        return items;
    }

    // ------------------------------------------------------------------ ranking

    /** 0 exact, 1 same prefix and case, 2 same prefix, 3 initial + letters in order, 4 contains, 5 letters in order, -1 no match. */
    static int score(String candidate, String query) {
        int ql = query.length();
        if (ql == 0) {
            return 3;
        }
        int cl = candidate.length();
        if (cl == ql && candidate.equalsIgnoreCase(query)) {
            return 0;
        }
        if (candidate.startsWith(query)) {
            return 1;
        }
        if (cl >= ql && candidate.regionMatches(true, 0, query, 0, ql)) {
            return 2;
        }
        if (cl > 0 && Character.toLowerCase(candidate.charAt(0)) == Character.toLowerCase(query.charAt(0))
                && subsequence(candidate, query)) {
            return 3;
        }
        for (int i = 1; i + ql <= cl; i++) {
            if (candidate.regionMatches(true, i, query, 0, ql)) {
                return 4;
            }
        }
        return subsequence(candidate, query) ? 5 : -1;
    }

    /** True if the letters of q appear in c in this order (ignoring case); no allocation, it runs for thousands of names. */
    private static boolean subsequence(String c, String q) {
        int j = 0;
        for (int i = 0; i < c.length() && j < q.length(); i++) {
            if (Character.toLowerCase(c.charAt(i)) == Character.toLowerCase(q.charAt(j))) {
                j++;
            }
        }
        return j == q.length();
    }

    private static int kindRank(Kind k) {
        return switch (k) {
            case METHOD, FIELD -> 0;
            case SNIPPET -> 1;
            case CLASS -> 2;
            case KEYWORD -> 3;
            case WORD -> 4;
            case PACKAGE -> 0;
        };
    }

    private static Result rank(List<Scored> scored, int start) {
        List<Item> items = scored.stream()
                .sorted(Comparator.<Scored>comparingInt(Scored::tier)
                        .thenComparingInt(s -> kindRank(s.item().kind()))
                        .thenComparingInt(Scored::pop)
                        .thenComparingInt(s -> s.item().label().length())
                        .thenComparing(s -> s.item().label()))
                .limit(MAX_ITEMS)
                .map(Scored::item)
                .toList();
        return items.isEmpty() ? Result.NONE : new Result(start, items);
    }

    // ------------------------------------------------------------------ imports

    private static boolean hasImport(String text, String fqn) {
        String code = JavaLexical.blank(text);
        String pkg = JdkClasses.packageOf(fqn);
        Pattern p = Pattern.compile("(?m)^[ \\t]*import\\s+(?:static\\s+)?(?:" + Pattern.quote(fqn) + "|" + Pattern.quote(pkg) + "\\.\\*)\\s*;");
        return p.matcher(code).find();
    }

    private static Edit importEdit(String text, String fqn) {
        String code = JavaLexical.blank(text);
        Matcher last = IMPORT_LINE.matcher(code);
        int end = -1;
        while (last.find()) {
            end = last.end();
        }
        if (end >= 0) {
            return new Edit(end, end, "\nimport " + fqn + ";");
        }
        Matcher pk = PACKAGE_LINE.matcher(code);
        if (pk.find()) {
            return new Edit(pk.end(), pk.end(), "\n\nimport " + fqn + ";");
        }
        return new Edit(0, 0, "import " + fqn + ";\n\n");
    }
}
