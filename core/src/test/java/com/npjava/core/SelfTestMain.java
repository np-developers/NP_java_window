package com.npjava.core;

import com.npjava.core.build.CompileRequest;
import com.npjava.core.build.CompileResult;
import com.npjava.core.build.Diagnostic;
import com.npjava.core.build.DiagnosticParser;
import com.npjava.core.build.JavacCompiler;
import com.npjava.core.completion.CompletionEngine;
import com.npjava.core.format.JavaFormatter;
import com.npjava.core.jdk.JdkInstallation;
import com.npjava.core.jdk.JdkLocator;
import com.npjava.core.jdk.JdkNotFoundException;
import com.npjava.core.project.JavaNames;
import com.npjava.core.project.MainClassFinder;
import com.npjava.core.project.SourceScanner;
import com.npjava.core.run.ArgumentSplitter;
import com.npjava.core.run.RunRequest;
import com.npjava.core.run.RunSession;
import com.npjava.core.settings.AppSettings;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

/**
 * Dependency-free test suite for the core module. Every compile/run test executes the REAL javac and java
 * executables of the JDK located by {@link JdkLocator} (system property npjava.jdk), as separate processes.
 * Exit code is non-zero if any test fails. SKIPPED tests are reported explicitly, never silently passed.
 */
public final class SelfTestMain {

    private interface Body { void run() throws Exception; }

    private static int passed;
    private static int failed;
    private static int skipped;
    private static JdkInstallation jdk;
    private static JavacCompiler compiler;
    private static Path tmpRoot;

    static final class Skip extends RuntimeException {
        private static final long serialVersionUID = 1L;
        Skip(String why) { super(why); }
    }

    // ------------------------------------------------------------------ harness

    /** Stand-in for the editor: lines have a fold count (how many folds hide them) and an optional marker. */
    private static final class FakeFoldHost implements com.npjava.core.project.FoldEngine.Host {
        com.npjava.core.project.FoldRegions regions;
        final int[] fold;
        final boolean[] marker;

        FakeFoldHost(String text) {
            regions = com.npjava.core.project.FoldRegions.compute(text);
            fold = new int[regions.lineCount()];
            marker = new boolean[regions.lineCount()];
        }

        public int paragraphCount() { return fold.length; }
        public boolean isHidden(int line) { return line >= 0 && line < fold.length && fold[line] > 0; }
        public boolean hasMarker(int line) { return line >= 0 && line < marker.length && marker[line]; }
        public void setMarker(int line, boolean on) { marker[line] = on; }
        public void rawFold(int header, int to) { for (int i = header + 1; i <= to; i++) { fold[i]++; } }
        public void rawUnfold(int header) { for (int i = header + 1; i < fold.length && fold[i] > 0; i++) { fold[i] = 0; } }
        public com.npjava.core.project.FoldRegions regions() { return regions; }

        String hiddenLines() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < fold.length; i++) {
                if (fold[i] > 0) { sb.append(sb.length() == 0 ? "" : ",").append(i); }
            }
            return sb.toString();
        }

        int maxFoldCount() { int m = 0; for (int f : fold) { m = Math.max(m, f); } return m; }
    }

    private static void test(String name, Body body) {
        try {
            body.run();
            passed++;
            System.out.println("PASS     " + name);
        } catch (Skip s) {
            skipped++;
            System.out.println("SKIPPED  " + name + "  -- " + s.getMessage());
        } catch (Throwable t) {
            failed++;
            System.out.println("FAIL     " + name + "\n         " + t);
            for (StackTraceElement e : t.getStackTrace()) {
                if (e.getClassName().startsWith("com.npjava")) {
                    System.out.println("           at " + e);
                    break;
                }
            }
        }
    }

    private static void check(boolean cond, String message) {
        if (!cond) {
            throw new AssertionError(message);
        }
    }

    private static void eq(Object expected, Object actual, String what) {
        if (!java.util.Objects.equals(expected, actual)) {
            throw new AssertionError(what + ": expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static Path write(Path dir, String rel, String content) throws IOException {
        Path f = dir.resolve(rel);
        Files.createDirectories(f.getParent());
        Files.writeString(f, content, StandardCharsets.UTF_8);
        return f;
    }

    private static Path newProject(String name) throws IOException {
        return Files.createDirectories(tmpRoot.resolve(name));
    }

    private static CompileResult compile(Path project, List<Path> sources, List<Path> sourcePath) throws Exception {
        return compiler.compile(new CompileRequest(sources, sourcePath, List.of(), project.resolve("_out"), project, null, false));
    }

    private record Outcome(String out, String err, RunSession.Exit exit, RunSession session) {}

    private static final class Collector implements RunSession.Listener {
        final StringBuffer out = new StringBuffer();
        final StringBuffer err = new StringBuffer();
        final CountDownLatch done = new CountDownLatch(1);
        volatile RunSession.Exit exit;

        @Override public void onOutput(RunSession.Stream s, String text) { (s == RunSession.Stream.STDOUT ? out : err).append(text); }
        @Override public void onExit(RunSession.Exit e) { exit = e; done.countDown(); }
    }

    private static Outcome compileAndRun(Path project, String file, String mainClass, List<String> args) throws Exception {
        Path src = project.resolve(file);
        CompileResult r = compile(project, List.of(src), List.of(SourceScanner.sourceRootOf(src)));
        check(r.success(), "compile failed:\n" + r.rawOutput());
        RunRequest req = RunRequest.forBuild(r, mainClass, List.of(), List.of(), args, project);
        Collector c = new Collector();
        RunSession s = RunSession.start(jdk, req, c);
        check(c.done.await(60, TimeUnit.SECONDS), "program did not finish within 60s");
        return new Outcome(c.out.toString(), c.err.toString(), c.exit, s);
    }

    private static void deleteTree(Path p) throws IOException {
        if (Files.exists(p)) {
            try (Stream<Path> w = Files.walk(p)) {
                for (Path x : (Iterable<Path>) w.sorted(Comparator.reverseOrder())::iterator) {
                    Files.deleteIfExists(x);
                }
            }
        }
    }

    // ------------------------------------------------------------------ main

    public static void main(String[] args) throws Exception {
        tmpRoot = Files.createTempDirectory("npjava test ");   // note the space: all tests run in a path with spaces
        System.setProperty("npjava.data", tmpRoot.resolve("data").toString());
        try {
            JdkLocator.Located located = JdkLocator.locate();
            jdk = located.jdk();
            compiler = new JavacCompiler(jdk);
            System.out.println("JDK under test : " + jdk.home() + "  [" + located.describe() + "]");
            System.out.println("javac          : " + jdk.javac());
            System.out.println("java           : " + jdk.java());
            System.out.println("temp dir       : " + tmpRoot);
            System.out.println();
        } catch (JdkNotFoundException e) {
            System.out.println("FATAL: " + e.getMessage());
            System.exit(2);
        }

        // ---------- live file tree
        test("DirectoryWatcher: reports created and deleted files/folders, bundled, ignores dot-files", () -> {
            Path dir = newProject("watched");
            java.util.concurrent.BlockingQueue<java.util.Set<Path>> got = new java.util.concurrent.LinkedBlockingQueue<>();
            try (var w = new com.npjava.core.project.DirectoryWatcher(150, got::add)) {
                w.setWatched(java.util.Set.of(dir));
                Files.writeString(dir.resolve(".hidden.tmp"), "x");
                check(got.poll(700, java.util.concurrent.TimeUnit.MILLISECONDS) == null, "dot-file must not be reported");
                Files.writeString(dir.resolve("A.java"), "class A {}");
                Files.writeString(dir.resolve("B.java"), "class B {}");
                var first = got.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                check(first != null && first.contains(dir.toAbsolutePath().normalize()), "create not reported: " + first);
                check(got.poll(600, java.util.concurrent.TimeUnit.MILLISECONDS) == null, "events were not bundled");
                Files.delete(dir.resolve("A.java"));
                var second = got.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                check(second != null && second.contains(dir.toAbsolutePath().normalize()), "delete not reported: " + second);
                // a newly watched sub folder and a released one
                Path sub = Files.createDirectory(dir.resolve("sub"));
                got.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                w.setWatched(java.util.Set.of(dir, sub));
                Files.writeString(sub.resolve("C.java"), "class C {}");
                var third = got.poll(5, java.util.concurrent.TimeUnit.SECONDS);
                check(third != null && third.contains(sub.toAbsolutePath().normalize()), "sub folder not reported: " + third);
                w.setWatched(java.util.Set.of(dir));
                Files.writeString(sub.resolve("D.java"), "class D {}");
                check(got.poll(700, java.util.concurrent.TimeUnit.MILLISECONDS) == null, "released folder still reported");
            }
        });

        // ---------- Find in Files
        test("FileSearch: case, whole word, regex, globs, binary files, hidden folders", () -> {
            Path dir = newProject("search");
            write(dir, "A.java", "class A {\n    int count = 1;\n    int Counter = 2; // count again\n}\n");
            write(dir, "sub/B.txt", "no match here\ncount\r\nCOUNT\n");
            write(dir, ".hidden/C.java", "count\n");
            Files.write(dir.resolve("D.class"), new byte[]{0, 1, 2, 'c', 'o', 'u', 'n', 't'});
            java.util.List<com.npjava.core.search.FileSearch.Match> got = new java.util.ArrayList<>();
            var all = new com.npjava.core.search.FileSearch.Query("count", false, false, false, List.of());
            var r = com.npjava.core.search.FileSearch.search(dir, all, got::add, () -> false, 1000);
            eq(5, r.matches(), "all case-insensitive matches (A.java: count, Counter, count; B.txt: count, COUNT)");
            eq(2, r.files(), "files with matches (hidden folder and binary file are skipped)");
            check(got.get(0).line() == 2 && got.get(0).column() == 9, "line/column of the first match: " + got.get(0));
            got.clear();
            var word = new com.npjava.core.search.FileSearch.Query("count", true, true, false, List.of("*.java"));
            r = com.npjava.core.search.FileSearch.search(dir, word, got::add, () -> false, 1000);
            eq(2, r.matches(), "whole word + match case + *.java: 'count' twice, not 'Counter'");
            got.clear();
            var re = new com.npjava.core.search.FileSearch.Query("int\\s+\\w+", false, false, true, List.of("*.java"));
            r = com.npjava.core.search.FileSearch.search(dir, re, got::add, () -> false, 1000);
            eq(2, r.matches(), "regex");
            r = com.npjava.core.search.FileSearch.search(dir, all, got::add, () -> false, 2);
            check(r.truncated() && r.matches() == 2, "result limit");
            try {
                com.npjava.core.search.FileSearch.compile(new com.npjava.core.search.FileSearch.Query("(", false, false, true, List.of()));
                throw new AssertionError("an invalid regex must be rejected");
            } catch (IllegalArgumentException expected) {
                check(expected.getMessage().startsWith("Invalid regular expression"), expected.getMessage());
            }
        });

        // ---------- snippets and the JDK class list
        test("CompletionEngine: sout / psvm snippets expand to the full code", () -> {
            var sout = CompletionEngine.snippetFor("sout").orElseThrow();
            var applied = CompletionEngine.apply("    sout", 8, 4, sout);
            check(applied.edits().get(0).text().equals("System.out.println();"), applied.edits().get(0).text());
            var psvm = CompletionEngine.snippetFor("psvm").orElseThrow();
            check(psvm.insert().startsWith("public static void main(String[] args) {"), psvm.insert());
            check(CompletionEngine.snippetFor("soutx").isEmpty(), "only exact abbreviations expand");
            var res = CompletionEngine.complete("class A {\n    void f() {\n        sou\n    }\n}\n", 36, false);
            check(res.items().stream().anyMatch(i -> i.label().equals("sout")), "sout is suggested for 'sou'");
        });
        test("CompletionEngine: JDK classes outside the common list are suggested only when the file imports them", () -> {
            CompletionEngine.installJdkIndex(List.of(
                    new com.npjava.core.completion.JdkIndex.Entry("java.sql.Connection", "interface"),
                    new com.npjava.core.completion.JdkIndex.Entry("java.sql.Date", "class"),
                    new com.npjava.core.completion.JdkIndex.Entry("java.util.Date", "class")));
            String plain = "class A { void f() { Conn";
            check(CompletionEngine.complete(plain, plain.length(), false).items().stream().noneMatch(i -> i.label().equals("Connection")),
                    "not imported: not suggested");
            String wild = "import java.sql.*;\nclass A { void f() { Conn";
            var rw = CompletionEngine.complete(wild, wild.length(), false);
            var conn = rw.items().stream().filter(i -> i.label().equals("Connection")).findFirst().orElseThrow();
            check(conn.importFqn() == null, "already imported by java.sql.*: no new import: " + conn);
            String single = "import java.sql.Connection;\nclass A { void f() { Conn";
            check(CompletionEngine.complete(single, single.length(), false).items().stream().anyMatch(i -> i.label().equals("Connection")),
                    "single import is suggested");
            var dates = CompletionEngine.complete("class A { void f() { Dat", 24, false);
            var dateItems = dates.items().stream().filter(i -> i.label().equals("Date")).toList();
            check(dateItems.size() == 1 && "java.util.Date".equals(dateItems.get(0).importFqn()),
                    "common java.util.Date only, no java.sql.Date alternative: " + dates.items());
            String sqlDate = "import java.sql.Date;\nclass A { void f() { Dat";
            var rs = CompletionEngine.complete(sqlDate, sqlDate.length(), false).items().stream().filter(i -> i.label().equals("Date")).toList();
            check(rs.size() == 1 && rs.get(0).importFqn() == null && rs.get(0).detail().contains("java.sql"), "imported java.sql.Date wins: " + rs);
        });
        test("CompletionEngine: java.lang classes are always suggested, without an import", () -> {
            String t = "class A { void f() { Strin";
            var s1 = CompletionEngine.complete(t, t.length(), false).items().stream().filter(i -> i.label().equals("String")).findFirst().orElseThrow();
            check(s1.importFqn() == null, "no import for java.lang: " + s1);
        });

        test("FoldRegions: blocks and block comments become foldable regions (VS Code / IntelliJ style)", () -> {
            String code = "/*\n * 2026/8/24\n */\n\n\npublic class final_var_demo {\n\n    final speed=60;\n\n    void run()\n    {\n"
                    + "        speed=90;\n    }\n\n\n    public static void main (String[] args)\n    {\n\n"
                    + "        final_var_demo f1 = new final_var_demo();\n\n    }\n}\n";
            var r = com.npjava.core.project.FoldRegions.compute(code);
            check(r.hideTo(0) == 2 && "...*/".equals(r.chip(0)), "block comment: " + r.hideTo(0) + " " + r.chip(0));
            check(r.hideTo(5) == 21 && "...}".equals(r.chip(5)), "class: " + r.hideTo(5));
            check(r.hideTo(10) == 12 && "...}".equals(r.chip(10)), "run() on the { line: " + r.hideTo(10));
            check(r.hideTo(16) == 20 && "...}".equals(r.chip(16)), "main on the { line: " + r.hideTo(16));
            check(!r.foldableAt(9) && !r.foldableAt(15) && !r.foldableAt(7), "lines without a block start have no arrow");
            check(r.count() == 4, "count " + r.count());

            var ie = com.npjava.core.project.FoldRegions.compute("if (a > 4) {\n    x();\n} else {\n    y();\n}\n");
            check(ie.hideTo(0) == 1 && "...".equals(ie.chip(0)), "if part keeps the '} else {' line: " + ie.hideTo(0) + " " + ie.chip(0));
            check(ie.hideTo(2) == 4 && "...}".equals(ie.chip(2)), "else part: " + ie.hideTo(2));

            var lam = com.npjava.core.project.FoldRegions.compute("run(() -> {\n    a();\n});\n");
            check(lam.hideTo(0) == 2 && "...});".equals(lam.chip(0)), "lambda closing keeps its tail: " + lam.chip(0));

            var one = com.npjava.core.project.FoldRegions.compute("void f() { g(); }\nint[] a = {1, 2};\n");
            check(one.count() == 0, "one-line blocks are not foldable");

            var lit = com.npjava.core.project.FoldRegions.compute("String s = \"{\";\n// {\n/* { */\nchar c = '{';\nint x;\n");
            check(lit.count() == 0, "braces in strings and comments are ignored");

            var empty = com.npjava.core.project.FoldRegions.compute("void f()\n{\n}\n");
            check(empty.hideTo(1) == 2 && "...}".equals(empty.chip(1)), "empty block over two lines");

            var open = com.npjava.core.project.FoldRegions.compute("class A {\n    void f() {\n");
            check(open.count() == 0, "unclosed braces (while typing) give no region");
            var stray = com.npjava.core.project.FoldRegions.compute("}\n}\nclass B {\n}\n");
            check(stray.count() == 1 && stray.hideTo(2) == 3, "stray closing braces are ignored");

            var cm = com.npjava.core.project.FoldRegions.compute("int a;\n/** doc\n * more\n */\nvoid f() {}\n/* x\n */ int b;\n");
            check(cm.hideTo(1) == 3 && "...*/".equals(cm.chip(1)), "javadoc region: " + cm.hideTo(1));
            check(!cm.foldableAt(5), "comment of two lines followed by code on the closing line keeps that line (nothing to hide)");
            check(com.npjava.core.project.FoldRegions.compute("").count() == 0 && com.npjava.core.project.FoldRegions.compute("x").lineCount() == 1,
                    "empty and one-line texts");

            // many lines: linear, no blow up
            StringBuilder big = new StringBuilder();
            for (int i = 0; i < 20000; i++) {
                big.append("void f").append(i).append("() {\n  a();\n}\n/* c\n */\n");
            }
            long t0 = System.nanoTime();
            var rb = com.npjava.core.project.FoldRegions.compute(big.toString());
            long ms = (System.nanoTime() - t0) / 1_000_000;
            check(rb.count() == 40000, "big file count " + rb.count());
            check(ms < 2000, "big file took " + ms + " ms");
        });
        test("FoldEngine: nested folds keep their state; Allman style classes fold and open correctly", () -> {
            // class test { main() { } } with the braces on their own lines, tabs like in the editor
            String allman = "class test\n{\n\tmain()\n\t{\n\t}\n}\n";
            FakeFoldHost h = new FakeFoldHost(allman);
            var e = new com.npjava.core.project.FoldEngine(h);
            e.toggle(3);                                      // fold main
            check(h.hiddenLines().equals("4") && e.isCollapsed(3) && !e.isCollapsed(1), "main folded: " + h.hiddenLines());
            e.toggle(1);                                      // fold the class over it
            check(h.hiddenLines().equals("2,3,4,5") && e.isCollapsed(1) && e.isCollapsed(3), "class folded: " + h.hiddenLines());
            check(h.maxFoldCount() == 1, "no line is hidden twice: " + h.maxFoldCount());
            e.toggle(1);                                      // open the class: main must stay folded
            check(h.hiddenLines().equals("4") && !e.isCollapsed(1) && e.isCollapsed(3), "class opened, main still folded: " + h.hiddenLines());
            e.toggle(3);
            check(h.hiddenLines().isEmpty() && !e.isCollapsed(3), "main opened: " + h.hiddenLines());

            // three nested loops: fold from the inside out, open from the outside in, one level at a time
            String loops = "for (a) {\n  for (b) {\n    for (c) {\n      x();\n    }\n  }\n}\n";
            FakeFoldHost l = new FakeFoldHost(loops);
            var le = new com.npjava.core.project.FoldEngine(l);
            le.toggle(2);
            le.toggle(1);
            le.toggle(0);
            check(l.hiddenLines().equals("1,2,3,4,5,6"), "all folded: " + l.hiddenLines());
            check(l.maxFoldCount() == 1, "no double hiding: " + l.maxFoldCount());
            le.toggle(0);
            check(l.hiddenLines().equals("2,3,4,5") && le.isCollapsed(1) && le.isCollapsed(2) && !le.isCollapsed(0),
                    "outer opened, the loops inside stay folded: " + l.hiddenLines());
            le.toggle(1);
            check(l.hiddenLines().equals("3,4") && le.isCollapsed(2), "middle opened, inner stays folded: " + l.hiddenLines());
            le.toggle(2);
            check(l.hiddenLines().isEmpty(), "inner opened: " + l.hiddenLines());

            // folding the outer one while the middle one is folded, then the caret lands inside (Find / error jump)
            le.toggle(2);
            le.toggle(0);
            le.reveal(3);
            check(l.hiddenLines().isEmpty(), "reveal opens every block above line 3: " + l.hiddenLines());
            le.toggle(1);                                     // a sibling state: middle folded alone
            le.toggle(1);
            check(l.hiddenLines().isEmpty(), "toggle twice = back to start");

            // a block whose brace was deleted must not keep lines hidden
            FakeFoldHost o = new FakeFoldHost("if (x) {\n  a();\n  b();\n}\n");
            var oe = new com.npjava.core.project.FoldEngine(o);
            oe.toggle(0);
            check(o.hiddenLines().equals("1,2,3") && oe.cleanUp(), "folded");
            o.regions = com.npjava.core.project.FoldRegions.compute("if (x)\n  a();\n  b();\n}\n");
            check(!oe.cleanUp() && o.hiddenLines().isEmpty() && !o.hasMarker(0), "region gone: lines are shown again: " + o.hiddenLines());

            // the same block on two lines with the closing line kept visible ("} else {")
            FakeFoldHost ie = new FakeFoldHost("if (a) {\n  x();\n} else {\n  y();\n}\n");
            var iee = new com.npjava.core.project.FoldEngine(ie);
            iee.toggle(0);
            iee.toggle(2);
            check(ie.hiddenLines().equals("1,3,4"), "if and else folded: " + ie.hiddenLines());
            iee.toggle(0);
            check(ie.hiddenLines().equals("3,4") && iee.isCollapsed(2), "if opened, else stays folded: " + ie.hiddenLines());
        });
        test("Applets: found (top level only, comments ignored); the viewer source is installed; the run request names it", () -> {
            Path dir = Files.createTempDirectory("npjava-applet");
            Path a = dir.resolve("AppletTest.java");
            Files.writeString(a, "import java.applet.Applet;\nimport java.awt.*;\n\npublic class AppletTest extends Applet {\n"
                    + "    public void paint(Graphics g) { }\n}\n/* class Ghost extends Applet {} */\n");
            var found = com.npjava.core.project.AppletFinder.find(a);
            check(found.size() == 1 && found.get(0).binaryName().equals("AppletTest") && found.get(0).line() == 4, "plain applet: " + found);

            Path b = dir.resolve("B.java");
            Files.writeString(b, "package demo.ui;\npublic class Swingy extends javax.swing.JApplet { class Inner extends java.applet.Applet {} }\n"
                    + "class Second extends java.applet.Applet { }\n");
            var many = com.npjava.core.project.AppletFinder.find(b);
            check(many.stream().map(c -> c.binaryName()).toList().equals(List.of("demo.ui.Swingy", "demo.ui.Second")),
                    "package, JApplet, qualified names, nested class skipped: " + many);

            Path c = dir.resolve("C.java");
            Files.writeString(c, "public class MyApplet extends Base { }\nclass X { String s = \"class Q extends Applet\"; }\n");
            check(com.npjava.core.project.AppletFinder.find(c).isEmpty(), "a class that merely has Applet in its name, and strings, are not applets");

            Path host = com.npjava.core.run.AppletHostSource.install(dir.resolve("runner"));
            String text = Files.readString(host);
            check(host.getFileName().toString().equals("AppletHost.java") && text.contains("public class AppletHost")
                    && text.contains("windowIconified") && text.contains("setStub"), "viewer source installed");
            long stamp = Files.getLastModifiedTime(host).toMillis();
            Thread.sleep(20);
            com.npjava.core.run.AppletHostSource.install(dir.resolve("runner"));
            check(Files.getLastModifiedTime(host).toMillis() == stamp, "an unchanged viewer file is not rewritten");
            Files.writeString(host, "old");
            com.npjava.core.run.AppletHostSource.install(dir.resolve("runner"));
            check(Files.readString(host).equals(text), "an outdated viewer file is replaced");
        });
        test("JdkIndex: the public classes of the JDK in use are read and cached", () -> {
            if (jdk == null) throw new Skip("no JDK");
            Path cache = newProject("jdkindex");
            var entries = com.npjava.core.completion.JdkIndex.loadOrBuild(jdk.home(), cache);
            if (entries.isEmpty()) throw new Skip("this JDK could not be indexed (needs JDK 11+)");
            check(entries.stream().anyMatch(e -> e.fqn().equals("java.lang.String") && e.kind().equals("class")), "java.lang.String");
            check(entries.stream().anyMatch(e -> e.fqn().equals("java.util.List") && e.kind().equals("interface")), "java.util.List is an interface");
            check(entries.stream().noneMatch(e -> e.fqn().contains("$") || e.fqn().startsWith("jdk.internal.") || e.fqn().startsWith("sun.")),
                    "no nested or internal classes");
            check(entries.size() > 1000, "a full JDK has thousands of public classes, found " + entries.size());
            var again = com.npjava.core.completion.JdkIndex.loadOrBuild(jdk.home(), cache);
            eq(entries.size(), again.size(), "the cached list is the same");
        });

        // ---------- JDK discovery
        test("JdkLocator: rejects a JRE-only home (no javac) with a clear message", () -> {
            Path fake = newProject("jre-only");
            Files.createDirectories(fake.resolve("bin"));
            boolean win = System.getProperty("os.name").toLowerCase().contains("win");
            Files.createFile(fake.resolve("bin").resolve(win ? "java.exe" : "java"));
            try {
                JdkInstallation.validate(fake);
                check(false, "should have been rejected");
            } catch (JdkNotFoundException e) {
                check(e.getMessage().contains("javac") && e.getMessage().contains("JRE"), e.getMessage());
            }
        });
        test("JdkLocator: bundled JDK is resolved relative to the install directory", () -> {
            Path install = newProject("install-root");
            try {
                Files.createSymbolicLink(install.resolve("jdk"), jdk.home());
            } catch (IOException | UnsupportedOperationException e) {
                throw new Skip("cannot create symlink on this system: " + e);
            }
            String saved = System.getProperty("npjava.jdk");
            System.clearProperty("npjava.jdk");
            try {
                JdkLocator.Located l = JdkLocator.locate(List.of(install), false);
                eq(JdkLocator.Source.BUNDLED, l.source(), "source");
                check(l.jdk().javac().startsWith(install.resolve("jdk").toAbsolutePath().normalize())
                        || l.jdk().javac().toString().contains("jdk"), "javac not under <install>/jdk: " + l.jdk().javac());
            } finally {
                if (saved != null) System.setProperty("npjava.jdk", saved);
            }
        });
        test("JdkLocator: missing bundled JDK and no dev fallback -> error listing tried locations", () -> {
            String saved = System.getProperty("npjava.jdk");
            System.clearProperty("npjava.jdk");
            try {
                Path empty = newProject("empty-install");
                try {
                    JdkLocator.locate(List.of(empty), false);
                    check(false, "should have failed");
                } catch (JdkNotFoundException e) {
                    check(e.getMessage().contains(empty.resolve("jdk").toString()), e.getMessage());
                }
            } finally {
                if (saved != null) System.setProperty("npjava.jdk", saved);
            }
        });

        // ---------- acceptance 1: Hello World, plus 9 & 10 (real javac/java executables used)
        test("[1] Hello World compiles and runs; [9] real javac and [10] real java executables were used", () -> {
            Path p = newProject("hello");
            write(p, "Hello.java", "public class Hello { public static void main(String[] a){ System.out.println(\"Hello, World!\"); } }");
            Path src = p.resolve("Hello.java");
            CompileResult r = compile(p, List.of(src), List.of(p));
            check(r.success(), r.rawOutput());
            eq(jdk.javac().toString(), r.command().get(0), "executable used for compilation");
            check(Files.isRegularFile(r.outputDir().resolve("Hello.class")), "Hello.class missing");
            RunRequest req = RunRequest.forBuild(r, "Hello", List.of(), List.of(), List.of(), p);
            Collector c = new Collector();
            RunSession s = RunSession.start(jdk, req, c);
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            eq(jdk.java().toString(), s.command().get(0), "executable used for execution");
            eq("Hello, World!", c.out.toString().strip(), "stdout");
            eq(0, c.exit.exitCode(), "exit code");
        });

        // ---------- 2: multiple classes
        test("[2] multiple classes: several files compiled together, classes in one file", () -> {
            Path p = newProject("multi");
            write(p, "Main.java", "public class Main { public static void main(String[] a){ System.out.println(new Helper().twice(21) + Other.tag()); } }\nclass Other { static String tag(){ return \"!\"; } }");
            write(p, "Helper.java", "public class Helper { int twice(int x){ return x*2; } }");
            CompileResult r = compile(p, List.of(p.resolve("Main.java"), p.resolve("Helper.java")), List.of());
            check(r.success(), r.rawOutput());
            RunRequest req = RunRequest.forBuild(r, "Main", List.of(), List.of(), List.of(), p);
            Collector c = new Collector();
            RunSession.start(jdk, req, c);
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            eq("42!", c.out.toString().strip(), "stdout");
        });
        test("[2b] compiling one file pulls referenced siblings in via -sourcepath", () -> {
            Path p = newProject("sourcepath");
            write(p, "Main.java", "public class Main { public static void main(String[] a){ System.out.println(Dep.value()); } }");
            write(p, "Dep.java", "public class Dep { static int value(){ return 7; } }");
            Outcome o = compileAndRun(p, "Main.java", "Main", List.of());
            eq("7", o.out.strip(), "stdout");
        });

        // ---------- 3: packages
        test("[3] package declarations: source root detection, nested packages, fully-qualified main", () -> {
            Path p = newProject("pkg");
            write(p, "src/com/acme/App.java", "package com.acme;\nimport com.acme.util.Greeter;\npublic class App { public static void main(String[] a){ System.out.println(Greeter.greet(\"pkg\")); } }");
            write(p, "src/com/acme/util/Greeter.java", "package com.acme.util;\npublic class Greeter { public static String greet(String n){ return \"hi \" + n; } }");
            Path app = p.resolve("src/com/acme/App.java");
            eq(p.resolve("src").toAbsolutePath().normalize(), SourceScanner.sourceRootOf(app), "source root");
            List<MainClassFinder.Candidate> mains = MainClassFinder.find(app);
            eq(1, mains.size(), "main count");
            eq("com.acme.App", mains.get(0).binaryName(), "binary name");
            Outcome o = compileAndRun(p, "src/com/acme/App.java", "com.acme.App", List.of());
            eq("hi pkg", o.out.strip(), "stdout");
        });
        test("[3b] whole-project compile (collectSources) with packages", () -> {
            Path p = newProject("pkg-all");
            write(p, "a/A.java", "package a;\npublic class A { public static void main(String[] x){ System.out.println(b.B.n()); } }");
            write(p, "b/B.java", "package b;\npublic class B { public static int n(){ return 5; } }");
            write(p, ".hidden/Skip.java", "this is not java");
            List<Path> all = SourceScanner.collectSources(p);
            eq(2, all.size(), "hidden folders must be skipped; got " + all);
            CompileResult r = compile(p, all, List.of());
            check(r.success(), r.rawOutput());
            check(Files.isRegularFile(r.outputDir().resolve("a/A.class")) && Files.isRegularFile(r.outputDir().resolve("b/B.class")), "class layout");
        });

        // ---------- 4: errors with useful locations
        test("[4] syntax error: file, line, column, message and source line are reported", () -> {
            Path p = newProject("syntax");
            write(p, "Bad.java", "public class Bad {\n    public static void main(String[] a) {\n        int x = 5\n        System.out.println(x);\n    }\n}\n");
            CompileResult r = compile(p, List.of(p.resolve("Bad.java")), List.of());
            check(!r.success(), "should fail");
            eq(1L, r.errorCount(), "error count");
            Diagnostic d = r.diagnostics().get(0);
            eq(Diagnostic.Severity.ERROR, d.severity(), "severity");
            eq("Bad.java", d.file().getFileName().toString(), "file");
            eq(3, d.line(), "line");
            check(d.column() > 0, "column");
            check(d.message().contains("';' expected"), d.message());
            check(d.sourceLine() != null && d.sourceLine().contains("int x = 5"), "source line: " + d.sourceLine());
        });
        test("[4b] semantic error: symbol/location detail is kept; several errors counted", () -> {
            Path p = newProject("semantic");
            write(p, "S.java", "public class S {\n  void f(){ int a = undefinedVar; String s = 5; }\n}\n");
            CompileResult r = compile(p, List.of(p.resolve("S.java")), List.of());
            check(!r.success(), "should fail");
            eq(2L, r.errorCount(), "error count");
            check(r.diagnostics().get(0).detail().contains("symbol"), "detail: " + r.diagnostics().get(0).detail());
            check(r.diagnostics().stream().allMatch(d -> d.line() == 2), "all on line 2");
        });
        test("[4c] warnings are reported and do not fail the build", () -> {
            Path p = newProject("warn");
            write(p, "W.java", "import java.util.*;\npublic class W { public static void main(String[] a){ List l = new ArrayList(); l.add(\"x\"); System.out.println(l); } }");
            CompileResult r = compile(p, List.of(p.resolve("W.java")), List.of());
            check(r.success(), r.rawOutput());
            check(r.warningCount() >= 1, "expected an unchecked warning; output was:\n" + r.rawOutput());
            check(r.diagnostics().stream().anyMatch(d -> d.severity() == Diagnostic.Severity.WARNING && d.line() == 2), "warning line");
        });
        test("[4d] DiagnosticParser handles Windows paths containing drive letter and spaces", () -> {
            String text = "C:\\Users\\me\\My Proj\\src\\Main.java:5: error: ';' expected\n        int x = 5\n                 ^\nC:\\Users\\me\\My Proj\\src\\Main.java:9: warning: [unchecked] unchecked call\n  symbol: x\n2 errors\n";
            List<Diagnostic> ds = DiagnosticParser.parse(text, Path.of("."));
            eq(2, ds.size(), "count");
            eq(5, ds.get(0).line(), "line 0");
            eq(18, ds.get(0).column(), "column 0");
            eq(9, ds.get(1).line(), "line 1");
            check(ds.get(0).file().toString().endsWith("Main.java"), "file " + ds.get(0).file());
            check(ds.get(0).file().toString().contains("My Proj"), "spaces preserved " + ds.get(0).file());
        });

        // ---------- 5: stdout + stderr, exit codes, exceptions, unicode
        test("[5] stdout and stderr are captured separately; exit code captured", () -> {
            Path p = newProject("streams");
            write(p, "Io.java", "public class Io { public static void main(String[] a){ System.out.println(\"to-out\"); System.err.println(\"to-err\"); System.exit(3); } }");
            Outcome o = compileAndRun(p, "Io.java", "Io", List.of());
            eq("to-out", o.out.strip(), "stdout");
            eq("to-err", o.err.strip(), "stderr");
            eq(3, o.exit.exitCode(), "exit code");
            check(!o.exit.stoppedByUser(), "not stopped by user");
        });
        test("[5b] uncaught exception: stack trace on stderr with line number, exit code 1", () -> {
            Path p = newProject("throws");
            write(p, "T.java", "public class T {\n public static void main(String[] a){\n  int[] x = new int[1];\n  x[2] = 1;\n }\n}\n");
            Outcome o = compileAndRun(p, "T.java", "T", List.of());
            check(o.err.contains("ArrayIndexOutOfBoundsException") && o.err.contains("T.java:4"), o.err);
            eq(1, o.exit.exitCode(), "exit code");
        });
        test("[5c] unicode output survives the process boundary (UTF-8)", () -> {
            Path p = newProject("unicode");
            write(p, "U.java", "public class U { public static void main(String[] a){ System.out.println(\"h\\u00e9llo \\u2713 \\u4e2d\\u6587\"); } }");
            Outcome o = compileAndRun(p, "U.java", "U", List.of());
            eq("h\u00e9llo \u2713 \u4e2d\u6587", o.out.strip(), "stdout");
        });
        test("[5d] command-line arguments (quotes, spaces) reach main(String[])", () -> {
            Path p = newProject("args");
            write(p, "A.java", "public class A { public static void main(String[] a){ System.out.println(a.length); for(String s: a) System.out.println(\"[\"+s+\"]\"); } }");
            List<String> parsed = ArgumentSplitter.split("one \"two words\" 'three x' four\\five \"\"");
            eq(List.of("one", "two words", "three x", "four\\five", ""), parsed, "split");
            Outcome o = compileAndRun(p, "A.java", "A", parsed);
            eq("5\n[one]\n[two words]\n[three x]\n[four\\five]\n[]", o.out.strip().replace("\r\n", "\n"), "stdout");
        });

        // ---------- 6: interactive input
        test("[6] interactive stdin: prompt without newline is visible BEFORE input; program reads what we send", () -> {
            Path p = newProject("stdin");
            write(p, "In.java", "import java.util.Scanner;\npublic class In { public static void main(String[] a){ Scanner sc = new Scanner(System.in); System.out.print(\"Name? \"); String n = sc.nextLine(); System.out.print(\"Age? \"); int age = sc.nextInt(); System.out.println(\"Hello \" + n + \", \" + (age+1)); } }");
            CompileResult r = compile(p, List.of(p.resolve("In.java")), List.of());
            check(r.success(), r.rawOutput());
            Collector c = new Collector();
            RunSession s = RunSession.start(jdk, RunRequest.forBuild(r, "In", List.of(), List.of(), List.of(), p), c);
            waitFor(() -> c.out.toString().contains("Name? "), "first prompt");
            check(s.isRunning(), "program must still be waiting for input");
            check(s.sendInput("Ada\n"), "send 1");
            waitFor(() -> c.out.toString().contains("Age? "), "second prompt");
            check(s.sendInput("36\n"), "send 2");
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            check(c.out.toString().contains("Hello Ada, 37"), c.out.toString());
            eq(0, c.exit.exitCode(), "exit code");
        });
        test("[6b] closing stdin delivers EOF to the program", () -> {
            Path p = newProject("eof");
            write(p, "E.java", "public class E { public static void main(String[] a) throws Exception { int n = System.in.read(); System.out.println(\"read=\" + n); } }");
            CompileResult r = compile(p, List.of(p.resolve("E.java")), List.of());
            Collector c = new Collector();
            RunSession s = RunSession.start(jdk, RunRequest.forBuild(r, "E", List.of(), List.of(), List.of(), p), c);
            s.closeInput();
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            eq("read=-1", c.out.toString().strip(), "stdout");
        });

        // ---------- 7: stop
        test("[7] Stop terminates a running program (and reports stoppedByUser)", () -> {
            Path p = newProject("stop");
            write(p, "Loop.java", "public class Loop { public static void main(String[] a) throws Exception { System.out.println(\"started\"); while(true){ Thread.sleep(100);} } }");
            CompileResult r = compile(p, List.of(p.resolve("Loop.java")), List.of());
            Collector c = new Collector();
            RunSession s = RunSession.start(jdk, RunRequest.forBuild(r, "Loop", List.of(), List.of(), List.of(), p), c);
            waitFor(() -> c.out.toString().contains("started"), "program start");
            check(s.isRunning(), "running before stop");
            s.stop();
            check(c.done.await(15, TimeUnit.SECONDS), "program did not terminate after stop()");
            check(c.exit.stoppedByUser(), "stoppedByUser");
            check(!s.isRunning(), "not running after stop");
        });
        test("[7b] Stop also kills a busy-loop (non-sleeping) program", () -> {
            Path p = newProject("stop2");
            write(p, "Busy.java", "public class Busy { public static void main(String[] a){ System.out.println(\"go\"); long x=0; while(true){ x++; } } }");
            CompileResult r = compile(p, List.of(p.resolve("Busy.java")), List.of());
            Collector c = new Collector();
            RunSession s = RunSession.start(jdk, RunRequest.forBuild(r, "Busy", List.of(), List.of(), List.of(), p), c);
            waitFor(() -> c.out.toString().contains("go"), "program start");
            s.stop();
            check(c.done.await(15, TimeUnit.SECONDS), "program did not terminate after stop()");
        });

        // ---------- stale class protection
        test("[safety] failed compile leaves NO stale classes and RunRequest refuses to run", () -> {
            Path p = newProject("stale");
            Path f = write(p, "Stale.java", "public class Stale { public static void main(String[] a){ System.out.println(\"v1\"); } }");
            CompileResult ok = compile(p, List.of(f), List.of());
            check(ok.success() && Files.isRegularFile(ok.outputDir().resolve("Stale.class")), "first build");
            Files.writeString(f, "public class Stale { public static void main(String[] a){ System.out.println(\"v2\") } }");
            CompileResult bad = compile(p, List.of(f), List.of());
            check(!bad.success(), "second build must fail");
            check(!Files.exists(bad.outputDir().resolve("Stale.class")), "stale Stale.class survived a failed compile");
            try {
                RunRequest.forBuild(bad, "Stale", List.of(), List.of(), List.of(), p);
                check(false, "RunRequest must refuse a failed build");
            } catch (IllegalStateException expected) {
                check(expected.getMessage().contains("did not succeed"), expected.getMessage());
            }
        });
        test("[safety] RunRequest reports a missing main class clearly", () -> {
            Path p = newProject("nomain");
            Path f = write(p, "N.java", "public class N { }");
            CompileResult r = compile(p, List.of(f), List.of());
            check(r.success(), r.rawOutput());
            try {
                RunRequest.forBuild(r, "Nope", List.of(), List.of(), List.of(), p);
                check(false, "should refuse");
            } catch (IllegalStateException e) {
                check(e.getMessage().contains("Nope") && e.getMessage().contains("not found"), e.getMessage());
            }
            eq(0, MainClassFinder.find(f).size(), "no main in N.java");
        });
        test("[safety] output directory not created by NPJAVA is never wiped", () -> {
            Path p = newProject("foreign");
            Path foreign = Files.createDirectories(p.resolve("precious"));
            Path file = write(foreign, "keep.txt", "do not delete");
            write(p, "F.java", "public class F {}");
            try {
                compiler.compile(new CompileRequest(List.of(p.resolve("F.java")), List.of(), List.of(), foreign, p, null, false));
                check(false, "should refuse");
            } catch (IOException e) {
                check(e.getMessage().contains("Refusing"), e.getMessage());
            }
            check(Files.exists(file), "foreign file must survive");
        });
        test("[paths] projects and sources in folders with spaces work end-to-end", () -> {
            Path p = newProject("my project with spaces");
            write(p, "sub folder/Sp.java", "package sub;\npublic class Sp { public static void main(String[] a){ System.out.println(new java.io.File(\".\").getAbsoluteFile().getParentFile().getName()); } }");
            // package 'sub' does not match 'sub folder' -> falls back to the file's folder; javac does not mind
            Outcome o = compileAndRun(p, "sub folder/Sp.java", "sub.Sp", List.of());
            eq("my project with spaces", o.out.strip(), "working directory is the project folder");
        });

        // ---------- release levels
        test("--release: older language level rejects newer syntax with a located error", () -> {
            if (jdk.supportedReleases().size() < 2) throw new Skip("this JDK image has no lib/ct.sym, so --release is unavailable here");
            Path p = newProject("release");
            write(p, "R.java", "public class R { public static void main(String[] a){ var x = 1; System.out.println(x); } }");
            CompileResult r = compiler.compile(new CompileRequest(List.of(p.resolve("R.java")), List.of(), List.of(), p.resolve("_out"), p, 8, false));
            check(!r.success() && r.diagnostics().stream().anyMatch(d -> d.severity() == Diagnostic.Severity.ERROR), r.rawOutput());
            CompileResult r17 = compiler.compile(new CompileRequest(List.of(p.resolve("R.java")), List.of(), List.of(), p.resolve("_out"), p, 17, false));
            check(r17.success(), r17.rawOutput());
        });

        // ---------- editor support logic
        test("MainClassFinder: ignores comments/strings, handles nested classes, varargs, several mains", () -> {
            String src = "package p;\n// public static void main(String[] a)\n/* static void main(String[] x) */\npublic class Outer {\n  String s = \"public static void main(String[] a)\";\n  public static void main(String... args) {}\n  static class Inner { public static void main(String[] a) {} }\n}\nclass Other { static public void main(final String args[]) {} }\n";
            List<MainClassFinder.Candidate> c = MainClassFinder.find(src, Path.of("Outer.java"));
            eq(List.of("p.Outer", "p.Outer$Inner", "p.Other"), c.stream().map(MainClassFinder.Candidate::binaryName).toList(), "mains");
            eq(6, c.get(0).line(), "line of first main");
        });
        test("JavaFormatter: re-indents, is idempotent, keeps text blocks and '});' intact", () -> {
            String messy = "public class A {\npublic static void main(String[] a) {\nif (true) {\nrun(() -> {\nx();\n});\n}\n\n\n\nString t = \"\"\"\n   keep {\n  me\n\"\"\";\n/* c\n* more } */\n}\n}\n";
            String f = JavaFormatter.format(messy);
            String expected = "public class A {\n    public static void main(String[] a) {\n        if (true) {\n            run(() -> {\n                x();\n            });\n        }\n\n        String t = \"\"\"\n   keep {\n  me\n\"\"\";\n        /* c\n         * more } */\n    }\n}\n";
            eq(expected, f, "formatted");
            eq(f, JavaFormatter.format(f), "idempotent");
        });
        test("JavaNames: identifier validation and new-class template", () -> {
            check(JavaNames.validateQualifiedName("com.acme.Main").isEmpty(), "valid");
            check(JavaNames.validateQualifiedName("com.class.Main").isPresent(), "keyword rejected");
            check(JavaNames.validateQualifiedName("1Bad").isPresent(), "digit start rejected");
            check(JavaNames.validateQualifiedName("a..b").isPresent(), "empty segment rejected");
            eq("package a.b;\n\npublic class C {\n    public static void main(String[] args) {\n        \n    }\n}\n", JavaNames.newClassSource("a.b", "C"), "template");
        });
        test("AppSettings: round-trip incl. lists and values with special characters", () -> {
            Path f = tmpRoot.resolve("settings-test.properties");
            AppSettings s = AppSettings.load(f);
            s.set("theme", "dark");
            s.setInt("font", 15);
            s.setList("open", List.of("C:\\a b\\X.java", "/x/y=z.java"));
            s.save();
            AppSettings t = AppSettings.load(f);
            eq("dark", t.get("theme", "light"), "theme");
            eq(15, t.getInt("font", 0), "font");
            eq(List.of("C:\\a b\\X.java", "/x/y=z.java"), t.getList("open"), "list");
            t.setList("open", List.of("only"));
            eq(List.of("only"), t.getList("open"), "list replaced");
        });

        // ---------- code completion (VS Code style)
        test("[C1] typing 'Sca' suggests Scanner first, with java.util import", () -> {
            String t = "public class A {\n  void f() {\n    Sca";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            check(!r.items().isEmpty(), "no items");
            var first = r.items().get(0);
            eq("Scanner", first.label(), "first item");
            eq("java.util.Scanner", first.importFqn(), "import");
            eq(t.length() - 3, r.replaceStart(), "replace start");
        });
        test("[C2] 'flo' suggests float and Float; 'impo' suggests import; 'ArL' finds ArrayList", () -> {
            var ce = com.npjava.core.completion.CompletionEngine.class;
            String a = "class A { void f() { flo";
            var labels = com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false).items().stream().map(i -> i.label()).toList();
            check(labels.contains("float") && labels.contains("Float"), "got " + labels);
            String b = "impo";
            check(com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false).items().stream().anyMatch(i -> i.label().equals("import")), "import keyword");
            String c = "class A { void f() { ArL";
            check(com.npjava.core.completion.CompletionEngine.complete(c, c.length(), false).items().stream().anyMatch(i -> i.label().equals("ArrayList")), "camel-hump ArL -> ArrayList");
            check(ce != null, "ce");
        });
        test("[C3] member completion: System.out.pri -> println/print/printf; Math.ma -> max; Integer.par -> parseInt", () -> {
            var E = com.npjava.core.completion.CompletionEngine.class;
            String a = "class A { void f() { System.out.pri";
            var la = com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false).items().stream().map(i -> i.label()).toList();
            check(la.contains("println") && la.contains("print") && la.contains("printf"), "got " + la);
            String b = "class A { void f() { Math.ma";
            check(com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false).items().stream().anyMatch(i -> i.label().equals("max")), "Math.max");
            String c = "class A { void f() { Integer.par";
            check(com.npjava.core.completion.CompletionEngine.complete(c, c.length(), false).items().stream().anyMatch(i -> i.label().equals("parseInt")), "Integer.parseInt");
            check(E != null, "E");
        });
        test("[C4] variable type is resolved: Scanner sc -> sc.next offers nextInt/nextLine; var x = new ArrayList() -> x.add", () -> {
            String a = "import java.util.Scanner;\nclass A { void f() { Scanner sc = new Scanner(System.in); int n = sc.next";
            var la = com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false).items().stream().map(i -> i.label()).toList();
            check(la.contains("nextInt") && la.contains("nextLine"), "got " + la);
            String b = "class A { void f() { var x = new ArrayList<String>(); x.ad";
            check(com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false).items().stream().anyMatch(i -> i.label().equals("add")), "x.add");
            String c = "class A { void f(String[] args) { args.le";
            check(com.npjava.core.completion.CompletionEngine.complete(c, c.length(), false).items().isEmpty(), "arrays are not resolved as their element type");
        });
        test("[C5] 'import java.util.Sc' completes to java.util.Scanner; 'import java.ut' offers the package", () -> {
            String a = "import java.util.Sc";
            var r = com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false);
            eq("java.util.Scanner", r.items().get(0).label(), "class");
            eq(7, r.replaceStart(), "replace start (after 'import ')");
            String b = "import java.ut";
            var rb = com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false);
            check(rb.items().stream().anyMatch(i -> i.label().equals("java.util") && i.retrigger()), "package item");
        });
        test("[C6] nothing is suggested inside comments and string literals", () -> {
            String a = "class A { // Sca";
            check(com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false).items().isEmpty(), "comment");
            String b = "class A { String s = \"Sca";
            check(com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false).items().isEmpty(), "string");
        });
        test("[C7] accepting Scanner adds the import after the package line; no duplicate when already imported", () -> {
            var E = com.npjava.core.completion.CompletionEngine.class;
            String t = "package a.b;\n\npublic class A {\n    void f() {\n        Sca";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            var item = r.items().get(0);
            var ap = com.npjava.core.completion.CompletionEngine.apply(t, t.length(), r.replaceStart(), item);
            String out = t;
            for (var ed : ap.edits()) out = out.substring(0, ed.from()) + ed.text() + out.substring(ed.to());
            check(out.startsWith("package a.b;\n\nimport java.util.Scanner;\n"), out);
            check(out.endsWith("Scanner"), out);
            eq(out.length(), ap.newCaret(), "caret at end of Scanner");
            // already imported
            String t2 = "import java.util.*;\npublic class A { void f() { Sca";
            var r2 = com.npjava.core.completion.CompletionEngine.complete(t2, t2.length(), false);
            var ap2 = com.npjava.core.completion.CompletionEngine.apply(t2, t2.length(), r2.replaceStart(), r2.items().get(0));
            eq(1, ap2.edits().size(), "no import edit when java.util.* is imported");
            check(E != null, "E");
        });
        test("[C8] snippets: 'sout' expands with caret inside; multi-line snippet keeps the line's indentation; method completion places caret", () -> {
            String t = "class A {\n    void f() {\n        sout";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            var sn = r.items().stream().filter(i -> i.kind() == com.npjava.core.completion.CompletionEngine.Kind.SNIPPET && i.label().equals("sout")).findFirst().orElseThrow();
            var ap = com.npjava.core.completion.CompletionEngine.apply(t, t.length(), r.replaceStart(), sn);
            String out = t.substring(0, r.replaceStart()) + ap.edits().get(0).text();
            eq("System.out.println();", ap.edits().get(0).text(), "sout text");
            eq(r.replaceStart() + "System.out.println(".length(), ap.newCaret(), "caret between the parentheses");
            String m = "class A {\n    void f() {\n        fori";
            var rm = com.npjava.core.completion.CompletionEngine.complete(m, m.length(), false);
            var fori = rm.items().stream().filter(i -> i.label().equals("fori") && i.kind() == com.npjava.core.completion.CompletionEngine.Kind.SNIPPET).findFirst().orElseThrow();
            var am = com.npjava.core.completion.CompletionEngine.apply(m, m.length(), rm.replaceStart(), fori);
            check(am.edits().get(0).text().contains("\n        }"), "indent kept: " + am.edits().get(0).text());
            check(out.length() > 0, "out");
        });
        test("[C9] a type declared in the file is not offered as a JDK class (no wrong import)", () -> {
            String t = "class Stack {}\nclass A { void f() { Stac";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            check(r.items().stream().filter(i -> i.label().equals("Stack")).allMatch(i -> i.importFqn() == null) && r.items().stream().anyMatch(i -> i.label().equals("Stack")), "locally declared Stack must be offered without a java.util import");
        });

        // ---------- completion of the user's own classes
        test("[C10] own class: 'MyInfo obj = new MyInfo(); obj.' lists MyInfo's instance methods and fields (not static ones)", () -> {
            String t = "class MyInfo {\n  String name;\n  static int count;\n  void display() {}\n  int getAge() { return 1; }\n  private void secret() {}\n}\n"
                    + "public class Main {\n  public static void main(String[] a) {\n    MyInfo obj = new MyInfo();\n    obj.";
            var labels = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false).items().stream().map(i -> i.label()).toList();
            check(labels.containsAll(List.of("display", "name", "getAge")), "got " + labels);
            check(!labels.contains("count"), "static member must not appear on an instance: " + labels);
            check(!labels.contains("secret"), "private member of another class must not appear: " + labels);
        });
        test("[C11] own class: prefix filtering and insert text ('obj.dis' -> display(); methods with parameters put the caret inside)", () -> {
            String t = "class MyInfo { void display() {} void show(int a, String b) {} }\nclass Main { void f() { MyInfo obj = new MyInfo(); obj.dis";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            eq("display", r.items().get(0).label(), "first");
            eq("display()", r.items().get(0).insert(), "insert for no-arg method");
            String u = "class MyInfo { void show(int a, String b) {} }\nclass Main { void f() { MyInfo obj = new MyInfo(); obj.sh";
            var ru = com.npjava.core.completion.CompletionEngine.complete(u, u.length(), false);
            eq("show($0)", ru.items().get(0).insert(), "insert for method with parameters");
            check(ru.items().get(0).detail().contains("int a, String b"), "detail shows parameters: " + ru.items().get(0).detail());
        });
        test("[C13] words: no member names after a dot, no locals of other methods, nothing declared only after the caret", () -> {
            var E = com.npjava.core.completion.CompletionEngine.class;
            String t = "import java.util.Scanner;\nclass A {\n  void f() { Thread t = new Thread(); t.start(); int count = 1; }\n  void g() { int total = 5;\n    ";
            check(E.getName() != null, "engine");
            java.util.function.Function<String, List<String>> labels = typed -> {
                String x = t + typed;
                return com.npjava.core.completion.CompletionEngine.complete(x, x.length(), false).items().stream().map(i -> i.label()).toList();
            };
            check(!labels.apply("sta").contains("start"), "t.start() elsewhere must not be suggested");
            check(!labels.apply("cou").contains("count"), "local of another method must not be suggested");
            check(labels.apply("tot").contains("total"), "local of this method is suggested");
            check(!labels.apply("uti").contains("util"), "import path parts are not suggested");
        });
        test("[C14] members of a JDK superclass are suggested only if the class extends it", () -> {
            String yes = "class A extends Thread {\n void g() { sta";
            check(com.npjava.core.completion.CompletionEngine.complete(yes, yes.length(), false).items().stream()
                    .anyMatch(i -> i.label().equals("start")), "extends Thread: start()");
            String no = "class A {\n void g() { Thread t = new Thread(); t.start(); sta";
            check(com.npjava.core.completion.CompletionEngine.complete(no, no.length(), false).items().stream()
                    .noneMatch(i -> i.label().equals("start")), "no extends: no start()");
        });
        test("[C15] 'sop' + Tab writes System.out.println(\"\"); with the caret between the quotes", () -> {
            var sop = com.npjava.core.completion.CompletionEngine.snippetFor("sop").orElseThrow();
            var applied = com.npjava.core.completion.CompletionEngine.apply("    sop", 7, 4, sop);
            eq("System.out.println(\"\");", sop.insert().replace("$0", ""), "text");
            eq("    System.out.println(\"".length(), applied.newCaret(), "caret");
        });
        test("[C12] class of ANOTHER file: members resolve; the class name is suggested only if same package or imported", () -> {
            String other = "package model;\npublic class MyInfo { public String getName() { return \"\"; } public void display() {} }";
            String t = "package app;\npublic class Main { void f() { MyInfo obj = new MyInfo(); obj.get";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false, List.of(other));
            check(r.items().stream().anyMatch(i -> i.label().equals("getName")), "member from other file");
            // other package, not imported: NOT suggested
            String t2 = "package app;\npublic class Main { void f() { MyI";
            var r2 = com.npjava.core.completion.CompletionEngine.complete(t2, t2.length(), false, List.of(other));
            check(r2.items().stream().noneMatch(i -> i.label().equals("MyInfo")), "other package, no import: " + r2.items());
            // imported one by one
            String t3 = "package app;\nimport model.MyInfo;\npublic class Main { void f() { MyI";
            var r3 = com.npjava.core.completion.CompletionEngine.complete(t3, t3.length(), false, List.of(other));
            var c3 = r3.items().stream().filter(i -> i.label().equals("MyInfo")).findFirst().orElseThrow();
            check(c3.importFqn() == null, "already imported, no second import");
            // imported as package
            String t4 = "package app;\nimport model.*;\npublic class Main { void f() { MyI";
            check(com.npjava.core.completion.CompletionEngine.complete(t4, t4.length(), false, List.of(other)).items().stream()
                    .anyMatch(i -> i.label().equals("MyInfo")), "model.* import");
            // same package: no import needed
            String same = "package model;\npublic class Main { void f() { MyI";
            var r5 = com.npjava.core.completion.CompletionEngine.complete(same, same.length(), false, List.of(other));
            check(r5.items().stream().anyMatch(i -> i.label().equals("MyInfo") && i.importFqn() == null), "same package: " + r5.items());
            // files without a package statement (even in the same folder) are not suggested to each other
            String d1 = "public class Helper { }";
            String d2 = "public class Main { void f() { Hel";
            check(com.npjava.core.completion.CompletionEngine.complete(d2, d2.length(), false, List.of(d1)).items().stream()
                    .noneMatch(i -> i.label().equals("Helper")), "default package neighbours are not suggested");
            // a class of the default package is not visible from a named package
            String t6 = "package app;\npublic class Main { void f() { Hel";
            check(com.npjava.core.completion.CompletionEngine.complete(t6, t6.length(), false, List.of(d1)).items().stream()
                    .noneMatch(i -> i.label().equals("Helper")), "default package class from named package");
            // the import line itself still completes classes of the project
            String imp = "package app;\nimport model.My";
            var ri = com.npjava.core.completion.CompletionEngine.complete(imp, imp.length(), false, List.of(other));
            check(ri.items().stream().anyMatch(i -> i.label().equals("model.MyInfo")), "import completion: " + ri.items());
            String imp2 = "package app;\nimport mod";
            check(com.npjava.core.completion.CompletionEngine.complete(imp2, imp2.length(), false, List.of(other)).items().stream()
                    .anyMatch(i -> i.label().equals("model") && i.retrigger()), "project package in import");
            // a class of the own package is not offered as an import
            String imp3 = "package model;\nimport model.My";
            check(com.npjava.core.completion.CompletionEngine.complete(imp3, imp3.length(), false, List.of(other)).items().stream()
                    .noneMatch(i -> i.label().equals("model.MyInfo")), "own package needs no import");
        });
        test("[C13] 'this.', 'new MyInfo().', static 'MyInfo.' and chained 'obj.getInfo().' all resolve", () -> {
            String base = "class Info { String text; int n; static int total; Info self() { return this; } static Info make() { return new Info(); } }\n";
            String a = base + "class Main { Info info; void f() { this.info.";
            check(com.npjava.core.completion.CompletionEngine.complete(a, a.length(), false).items().stream().anyMatch(i -> i.label().equals("text")), "this.info.");
            String b = base + "class Main { void f() { new Info().";
            check(com.npjava.core.completion.CompletionEngine.complete(b, b.length(), false).items().stream().anyMatch(i -> i.label().equals("self")), "new Info().");
            String c = base + "class Main { void f() { Info.";
            var lc = com.npjava.core.completion.CompletionEngine.complete(c, c.length(), false).items().stream().map(i -> i.label()).toList();
            check(lc.contains("total") && lc.contains("make") && !lc.contains("text"), "static: " + lc);
            String d = base + "class Main { void f() { Info x = Info.make(); x.self().";
            check(com.npjava.core.completion.CompletionEngine.complete(d, d.length(), false).items().stream().anyMatch(i -> i.label().equals("text")), "chained call");
            String e = base + "class Main { void f() { Scanner sc = new Scanner(System.in); sc.nextLine().tr";
            check(com.npjava.core.completion.CompletionEngine.complete(e, e.length(), false).items().stream().anyMatch(i -> i.label().equals("trim")), "JDK chain: nextLine() returns String");
        });
        test("[C14] inheritance: subclass object sees superclass members (user and JDK); enum constants after 'Color.'", () -> {
            String t = "class Animal { void eat() {} }\nclass Dog extends Animal { void bark() {} }\nclass Main { void f() { Dog d = new Dog(); d.";
            var l = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false).items().stream().map(i -> i.label()).toList();
            check(l.contains("bark") && l.contains("eat"), "got " + l);
            String j = "class Job extends Thread { void work() {} }\nclass Main { void f() { Job j = new Job(); j.sta";
            check(com.npjava.core.completion.CompletionEngine.complete(j, j.length(), false).items().stream().anyMatch(i -> i.label().equals("start")), "JDK superclass Thread.start");
            String e = "enum Color { RED, GREEN(2), BLUE { }; void paint() {} }\nclass Main { void f() { Color.";
            var le = com.npjava.core.completion.CompletionEngine.complete(e, e.length(), false).items().stream().map(i -> i.label()).toList();
            check(le.containsAll(List.of("RED", "GREEN", "BLUE")), "enum constants: " + le);
        });
        test("[C15] inside a class, its own methods/fields are suggested while typing, including private ones", () -> {
            String t = "public class Main {\n  private int counter;\n  private void helper() {}\n  void f() {\n    hel";
            var r = com.npjava.core.completion.CompletionEngine.complete(t, t.length(), false);
            var m = r.items().stream().filter(i -> i.label().equals("helper")).findFirst().orElseThrow();
            eq(com.npjava.core.completion.CompletionEngine.Kind.METHOD, m.kind(), "kind");
            String u = "public class Main {\n  private int counter;\n  void f() {\n    this.cou";
            check(com.npjava.core.completion.CompletionEngine.complete(u, u.length(), false).items().stream().anyMatch(i -> i.label().equals("counter")), "this.counter (private, same class)");
        });
        test("[C16] SourceIndex: records, generics, annotations, overloads, nested types and array initialisers do not confuse the scanner", () -> {
            String src = "package p;\npublic class Box<T> extends Base {\n  @Deprecated public static final int[] DATA = {1, 2, 3};\n  private java.util.Map<String, java.util.List<Integer>> map = new java.util.HashMap<>();\n"
                    + "  @Override public <R> R convert(java.util.function.Function<T, R> f) { return null; }\n  void over() {}\n  void over(int a) {}\n  Box() {}\n  static class Inner { void deep() {} }\n  record Pair(int x, String y) {}\n}\n";
            var classes = com.npjava.core.completion.SourceIndex.parse(src);
            var box = classes.stream().filter(c -> c.name.equals("Box")).findFirst().orElseThrow();
            eq("Base", box.superName, "superclass");
            eq("p.Box", box.fqn(), "fqn");
            var names = box.members.stream().map(m -> m.name()).toList();
            check(names.containsAll(List.of("DATA", "map", "convert", "over")), "members " + names);
            check(!names.contains("deep"), "nested class members belong to the nested class: " + names);
            check(!names.contains("Box"), "constructor is not a member: " + names);
            var inner = classes.stream().filter(c -> c.name.equals("Inner")).findFirst().orElseThrow();
            check(inner.members.stream().anyMatch(m -> m.name().equals("deep")), "Inner.deep");
            var pair = classes.stream().filter(c -> c.name.equals("Pair")).findFirst().orElseThrow();
            check(pair.members.stream().map(m -> m.name()).toList().containsAll(List.of("x", "y")), "record accessors");
        });

        // ---------- terminal emulator
        test("[T1] terminal: text, CRLF, colors (16/256/truecolor), attributes and reset", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(20, 5);
            t.write("hello\r\nworld");
            eq("hello", t.line(0).text(), "row 0");
            eq("world", t.line(1).text(), "row 1");
            t.write("\u001b[2J\u001b[H\u001b[31mR\u001b[1;42mG\u001b[0mD\u001b[38;5;200mE\u001b[38;2;1;2;3mF\u001b[7mI");
            var l = t.line(0);
            eq(1, l.fg[0], "red");
            eq(com.npjava.core.terminal.TerminalScreen.DEFAULT, l.bg[0], "default bg");
            eq(2, l.bg[1], "green bg");
            check((l.attr[1] & com.npjava.core.terminal.TerminalScreen.BOLD) != 0, "bold");
            eq(com.npjava.core.terminal.TerminalScreen.DEFAULT, l.fg[2], "reset");
            eq(0, (int) l.attr[2], "reset attrs");
            eq(200, l.fg[3], "256 color");
            eq(com.npjava.core.terminal.TerminalScreen.RGB_FLAG | 0x010203, l.fg[4], "truecolor");
            check((l.attr[5] & com.npjava.core.terminal.TerminalScreen.INVERSE) != 0, "inverse");
        });
        test("[T2] terminal: cursor movement, absolute positioning, erase line/display, backspace, tabs, delete/insert chars", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(20, 5);
            t.write("abc\u001b[2DX");
            eq("aXc", t.line(0).text(), "CUB then overwrite");
            t.write("\u001b[3;5HZ");
            eq("    Z", t.line(2).text(), "CUP row 3 col 5");
            t.write("\u001b[1;1H\u001b[K");
            eq("", t.line(0).text(), "EL 0 from (1,1)");
            t.write("hello\b\bXY");
            eq("helXY", t.line(0).text(), "backspace overwrite");
            t.write("\u001b[1;2H\u001b[2P");
            eq("hXY", t.line(0).text(), "DCH");
            t.write("\u001b[1;2H\u001b[2@");
            eq("h  XY", t.line(0).text(), "ICH");
            t.write("\u001b[2J");
            eq("", t.line(2).text(), "ED 2");
            t.write("\u001b[1;1Ha\tb");
            eq("a       b", t.line(0).text(), "tab stop at column 8");
        });
        test("[T3] terminal: scrolling feeds the scrollback; auto-wrap is deferred like a real terminal", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(5, 3);
            t.write("1\r\n2\r\n3\r\n4");
            eq(1, t.scrollbackSize(), "one line scrolled off");
            eq("1", t.line(0).text(), "history");
            eq("2", t.line(1).text(), "screen row 0");
            eq("4", t.line(3).text(), "screen row 2");
            var w = new com.npjava.core.terminal.TerminalScreen(5, 3);
            w.write("abcde");
            eq(4, w.cursorX(), "cursor waits at the last column");
            eq(0, w.cursorY(), "still on row 0");
            w.write("f");
            eq("abcde", w.line(0).text(), "row 0");
            eq("f", w.line(1).text(), "wrapped");
        });
        test("[T4] terminal: alternate screen (full-screen programs) is restored; scroll region; reverse index", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(10, 4);
            t.write("main");
            t.write("\u001b[?1049h\u001b[HALT");
            check(t.altScreen(), "alt active");
            eq("ALT", t.line(0).text(), "alt content");
            t.write("\u001b[?1049l");
            check(!t.altScreen(), "alt left");
            eq("main", t.line(0).text(), "main screen restored");
            eq(0, t.scrollbackSize(), "alt screen never writes scrollback");
            var r = new com.npjava.core.terminal.TerminalScreen(6, 4);
            r.write("A\r\nB\r\nC\r\nD\u001b[2;3r\u001b[3;1H\n");
            eq("A", r.line(0).text(), "above the region untouched");
            eq("D", r.line(3).text(), "below the region untouched");
            r.write("\u001b[2;1H\u001bM");
            eq("", r.line(1).text(), "reverse index scrolled the region down");
        });
        test("[T5] terminal: answers cursor-position and device queries (ConPTY waits for them)", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(20, 5);
            var got = new java.util.ArrayList<String>();
            t.setResponder(got::add);
            t.write("\u001b[6n");
            t.write("ab\u001b[6n\u001b[c\u001b[5n");
            eq("\u001b[1;1R", got.get(0), "initial position");
            eq("\u001b[1;3R", got.get(1), "after two characters");
            check(got.get(2).startsWith("\u001b[?"), "device attributes: " + got.get(2));
            eq("\u001b[0n", got.get(3), "status ok");
        });
        test("[T6] terminal: modes (cursor visibility, bracketed paste, app cursor keys), title, charset and unknown sequences are harmless", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(20, 5);
            t.write("\u001b[?25l\u001b[?2004h\u001b[?1h");
            check(!t.cursorVisible() && t.bracketedPaste() && t.appCursorKeys(), "modes on");
            t.write("\u001b[?25h\u001b[?2004l\u001b[?1l");
            check(t.cursorVisible() && !t.bracketedPaste() && !t.appCursorKeys(), "modes off");
            t.write("\u001b]0;My Shell\u0007\u001b(B\u001b[?9999z\u001b[>5uOK\u001bP1$r0m\u001b\\!");
            eq("My Shell", t.title(), "OSC title");
            eq("OK!", t.line(0).text(), "stray sequences did not leak into the text");
            t.write("\u00e9\u2713\u4e2d");
            eq("OK!\u00e9\u2713\u4e2d", t.line(0).text(), "unicode");
        });
        test("[T7] terminal: a PSReadLine-style prompt redraw (carriage return, erase, re-print) leaves the right line", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(40, 5);
            t.write("PS C:\\> dir");
            t.write("\r\u001b[K\u001b[93mPS C:\\> \u001b[0mdir\u001b[1D\u001b[1D");
            eq("PS C:\\> dir", t.line(0).text(), "line content");
            eq(9, t.cursorX(), "cursor two columns left of the end (11 characters printed)");
            eq(11, t.line(0).fg[0], "prompt is bright yellow (palette index 11)");
            eq(com.npjava.core.terminal.TerminalScreen.DEFAULT, t.line(0).fg[8], "text after the reset uses the default color");
        });
        test("[T8] terminal: resize keeps content, pushes lines that no longer fit into scrollback", () -> {
            var t = new com.npjava.core.terminal.TerminalScreen(10, 4);
            t.write("1\r\n2\r\n3\r\n4");
            t.resize(10, 2);
            eq(2, t.rows(), "rows");
            eq(2, t.scrollbackSize(), "two lines moved to history");
            eq("3", t.line(2).text(), "kept row");
            eq("4", t.line(3).text(), "cursor row kept");
            t.resize(6, 5);
            eq(6, t.cols(), "cols");
            check(t.cursorX() < 6 && t.cursorY() < 5, "cursor inside");
        });
        test("[T9] terminal keys: arrows (normal/application), modifiers, function keys, Ctrl+letters, bracketed paste", () -> {
            var K = com.npjava.core.terminal.TerminalKeys.class;
            eq("\u001b[A", com.npjava.core.terminal.TerminalKeys.special("UP", false, false, false, false), "up");
            eq("\u001bOA", com.npjava.core.terminal.TerminalKeys.special("UP", false, false, false, true), "up (application mode)");
            eq("\u001b[1;5D", com.npjava.core.terminal.TerminalKeys.special("LEFT", true, false, false, false), "ctrl+left");
            eq("\u001b[3~", com.npjava.core.terminal.TerminalKeys.special("DELETE", false, false, false, false), "delete");
            eq("\u001b[15~", com.npjava.core.terminal.TerminalKeys.special("F5", false, false, false, false), "F5");
            eq("\u001b[Z", com.npjava.core.terminal.TerminalKeys.special("TAB", false, false, true, false), "shift+tab");
            eq("\r", com.npjava.core.terminal.TerminalKeys.special("ENTER", false, false, false, false), "enter");
            eq("\u007f", com.npjava.core.terminal.TerminalKeys.special("BACK_SPACE", false, false, false, false), "backspace");
            check(com.npjava.core.terminal.TerminalKeys.special("A", false, false, false, false) == null, "letters are not special");
            eq("\u0003", com.npjava.core.terminal.TerminalKeys.control('c'), "ctrl+c");
            eq("\u0004", com.npjava.core.terminal.TerminalKeys.control('D'), "ctrl+d");
            eq("\u001b[200~a\rb\u001b[201~", com.npjava.core.terminal.TerminalKeys.paste("a\r\nb", true), "bracketed paste");
            eq("a\rb", com.npjava.core.terminal.TerminalKeys.paste("a\nb", false), "plain paste");
            check(K != null, "K");
        });

        // ---------- [12] ECJ must not exist anywhere in the Windows project
        test("[12] ECJ / Eclipse JDT is absent from classpath, sources and build files", () -> {
            for (String cls : List.of("org.eclipse.jdt.internal.compiler.batch.Main", "org.eclipse.jdt.core.compiler.CompilationProgress")) {
                try {
                    Class.forName(cls);
                    check(false, cls + " is on the classpath");
                } catch (ClassNotFoundException expected) {
                    // good
                }
            }
            String dir = System.getProperty("npjava.projectDir");
            if (dir == null) throw new Skip("npjava.projectDir not set");
            Path root = Path.of(dir);
            String[] banned = {"org.eclipse.jdt", "eclipse.jdt", "ecj", "com.android.dx", "dalvik", "DexClassLoader"};
            int scanned = 0;
            try (Stream<Path> walk = Files.walk(root)) {
                for (Path f : (Iterable<Path>) walk.filter(Files::isRegularFile)::iterator) {
                    String rel = root.relativize(f).toString().replace('\\', '/');
                    boolean candidate = (rel.endsWith(".java") || rel.endsWith(".kts") || rel.endsWith(".ps1")
                            || rel.endsWith(".properties") || rel.endsWith(".css") || rel.endsWith(".toml"))
                            && !rel.startsWith("core/src/test/") && !rel.contains("/build/") && !rel.startsWith("build/")
                            && !rel.startsWith(".gradle/") && !rel.startsWith("gradle/");
                    if (!candidate) continue;
                    scanned++;
                    String text = Files.readString(f, StandardCharsets.UTF_8).toLowerCase();
                    for (String b : banned) {
                        check(!text.contains(b.toLowerCase()), rel + " mentions '" + b + "'");
                    }
                }
            }
            check(scanned > 10, "scan looked at too few files: " + scanned);
        });

        // ---------- class files beside the sources (no -d)
        test("[S1] no output dir: class files are written next to the .java file, in the package folder", () -> {
            Path p = newProject("beside");
            write(p, "src/com/acme/App.java", "package com.acme;\nimport com.acme.util.Greeter;\npublic class App { public static void main(String[] a){ System.out.println(Greeter.greet(\"x\")); } }");
            write(p, "src/com/acme/util/Greeter.java", "package com.acme.util;\npublic class Greeter { public static String greet(String n){ return \"hi \" + n; } }");
            Path app = p.resolve("src/com/acme/App.java");
            Path root = SourceScanner.sourceRootOf(app);
            CompileResult r = compiler.compile(new CompileRequest(List.of(app), List.of(root), List.of(), null, p, null, false));
            check(r.success(), r.rawOutput());
            check(Files.isRegularFile(p.resolve("src/com/acme/App.class")), "App.class not beside App.java");
            check(Files.isRegularFile(p.resolve("src/com/acme/util/Greeter.class")), "Greeter.class not beside Greeter.java");
            check(!Files.exists(p.resolve("com")), "no package folders may appear outside the source tree");
            RunRequest req = RunRequest.forSourceBuild(r, "com.acme.App", List.of(root), List.of(), List.of(), p);
            Collector c = new Collector();
            RunSession.start(jdk, req, c);
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            eq("hi x", c.out.toString().strip(), "stdout");
        });
        test("[S2] default-package file: class file lands in the same folder as the source", () -> {
            Path p = newProject("beside-default");
            write(p, "Solo.java", "public class Solo { public static void main(String[] a){ System.out.println(\"solo\"); } }");
            Path f = p.resolve("Solo.java");
            CompileResult r = compiler.compile(new CompileRequest(List.of(f), List.of(p), List.of(), null, p, null, false));
            check(r.success(), r.rawOutput());
            check(Files.isRegularFile(p.resolve("Solo.class")), "Solo.class missing");
            RunRequest req = RunRequest.forSourceBuild(r, "Solo", List.of(p), List.of(), List.of(), p);
            Collector c = new Collector();
            RunSession.start(jdk, req, c);
            check(c.done.await(60, TimeUnit.SECONDS), "timeout");
            eq("solo", c.out.toString().strip(), "stdout");
        });
        test("[S3] forSourceBuild refuses a failed build and a main class that has no class file", () -> {
            Path p = newProject("beside-refuse");
            write(p, "Bad.java", "public class Bad { void f( { } }");
            CompileResult bad = compiler.compile(new CompileRequest(List.of(p.resolve("Bad.java")), List.of(p), List.of(), null, p, null, false));
            check(!bad.success(), "should fail");
            try {
                RunRequest.forSourceBuild(bad, "Bad", List.of(p), List.of(), List.of(), p);
                check(false, "should refuse a failed build");
            } catch (IllegalStateException expected) {
                // ok
            }
            write(p, "Ok.java", "public class Ok { public static void main(String[] a){} }");
            CompileResult ok = compiler.compile(new CompileRequest(List.of(p.resolve("Ok.java")), List.of(p), List.of(), null, p, null, false));
            check(ok.success(), ok.rawOutput());
            try {
                RunRequest.forSourceBuild(ok, "Missing", List.of(p), List.of(), List.of(), p);
                check(false, "should refuse a missing class");
            } catch (IllegalStateException expected) {
                // ok
            }
        });
        test("[S4] layoutMatchesPackage / packageTarget: file in the wrong folder is detected and a target is computed", () -> {
            Path p = newProject("layout");
            Path good = write(p, "src/com/acme/Good.java", "package com.acme;\npublic class Good {}");
            Path bad = write(p, "src/Bad.java", "package com.acme.util;\npublic class Bad {}");
            Path none = write(p, "src/None.java", "public class None {}");
            check(SourceScanner.layoutMatchesPackage(good), "good layout flagged");
            check(!SourceScanner.layoutMatchesPackage(bad), "bad layout not flagged");
            check(SourceScanner.layoutMatchesPackage(none), "default package flagged");
            eq(p.resolve("src/com/acme/util/Bad.java").toAbsolutePath().normalize(), SourceScanner.packageTarget(bad), "target");
            eq(none.toAbsolutePath().normalize(), SourceScanner.packageTarget(none), "default package target");
        });

        System.out.println();
        System.out.printf("%d passed, %d failed, %d skipped%n", passed, failed, skipped);
        try {
            deleteTree(tmpRoot);
        } catch (IOException ignored) {
            // best effort
        }
        System.exit(failed == 0 ? 0 : 1);
    }

    private interface Cond { boolean ok(); }

    private static void waitFor(Cond c, String what) throws InterruptedException {
        long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
        while (!c.ok()) {
            if (System.nanoTime() > end) {
                throw new AssertionError("timed out waiting for: " + what);
            }
            Thread.sleep(20);
        }
    }
}
