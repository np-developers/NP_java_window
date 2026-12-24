# NPJAVA-Windows

A JavaFX Java IDE for Windows. It compiles with the **real `javac`** and runs with the **real `java`** of a full JDK that
is bundled inside the installer, in separate OS processes. There is no ECJ and no embedded compiler library anywhere.

```
core/   pure Java, no UI, no dependencies   JDK discovery, javac wrapper, diagnostics parser, process runner,
                                            main-class finder, formatter, settings, test suite
ui/     JavaFX + RichTextFX                 editor tabs, project explorer, console, problems, menus, themes
scripts/                                    build-installer.ps1, npjava.ico
```

## Build prerequisites (Windows 10/11 x64)
* JDK 21 on `JAVA_HOME` (provides `jpackage`), internet access for the first Gradle build.
* A full JDK 25 installed (default `C:\Program Files\Eclipse Adoptium\jdk-25.0.4.101-hotspot`); it is the JDK that is bundled.
* WiX Toolset **3.x** (`candle.exe`, `light.exe` on PATH); required by `jpackage` for installers.
* Nothing else: Gradle comes from the wrapper (`gradlew.bat`).

## Develop
```
gradlew :core:selfTest          # core tests against the JDK running Gradle (or -Pnpjava.jdk=<jdk home>)
gradlew :ui:run                 # start the IDE; uses JAVA_HOME as the JDK (development fallback only)
```

## Build the installer
```
powershell -ExecutionPolicy Bypass -File scripts\build-installer.ps1
# options: -JdkHome "C:\path\to\jdk"  -AppVersion 1.0.1  -SkipTests
```
Result: `dist\NPJAVA-<version>.msi`. The script builds the app image, copies the **full JDK** (the one at `-JdkHome`, nothing is
downloaded) to `<install>\jdk`, runs `jdk\bin\javac.exe -version` and `java.exe -version` to prove it works, then builds the
installer. Installer size is roughly 150-250 MB because a complete JDK is shipped (it is needed for `javac`).

## How the JDK is found (`JdkLocator`)
1. `-Dnpjava.jdk=<dir>` (explicit override; an invalid value is an error, never silently ignored).
2. `<install dir>\jdk` (install dir = folder of the jpackage launcher). **This is what an installed copy uses.**
3. Only when not running from an installed package: `JAVA_HOME`, then the JVM running the IDE.
4. More JDKs: the **JDK** menu lets the user add JDK folders (each is checked: `bin\javac` must exist and run). The PC is
   never searched for JDKs.
A JRE-only folder (no `javac`) is rejected with an explicit message. Nothing is downloaded at runtime.

## Using the IDE
* F5 Run current file, F9 Compile, Ctrl+F2 Stop, Shift+F5 / Shift+F9 run/compile whole project.
* Run/Compile current file puts the file's source root on the class path, so sibling classes (also already compiled ones in
  package folders) are found; package roots are detected from the `package` line. "Compile Project" compiles every `.java`
  under the opened folder (hidden folders skipped).
* The `.java` file always stays where it is. `.class` files are written to `<source root>/<package folders>/`
  (javac `-d`), so a file whose folder does not match its `package` line is compiled and run without being moved.
  A run can only be created from a successful build, so a failed compile never runs old classes.
* With JDK 25 the new launch forms work: `void main()`, instance `main`, and files without a class declaration.
* Split editor (Ctrl+\\, View menu, tab right-click menu): two groups of tabs side by side or stacked.
  Tabs can be dragged like in a browser: reorder them inside a group, or drop one on the other group to move it there.
* Auto Save (File menu, below Save All) and Code Font (View menu, below Dark Theme; the font size is View > Increase / Decrease
  Font); changes apply at once. Five coding fonts are built
  into the app (JetBrains Mono, IBM Plex Mono, Geist Mono, Red Hat Mono, DM Mono; SIL Open Font License, texts in
  `ui/src/main/resources/com/npjava/ui/fonts`), so no font has to be installed.
* Menus: every entry is a normal JavaFX menu item, so a click runs the command and closes the menu, and its shortcut is
  drawn on the right edge (`ui/.../Shortcut.java` writes the keys the Windows way: `Ctrl+\``, `Ctrl+=`). Only Auto Save, Dark Theme,
  Code Font and Increase / Decrease Font stay open on a click (`StayOpenItem` in `MainWindow`), so they can be clicked again.
  The right-click menus (editor, tab, file tree) show their shortcuts too. Clicking "JDK" opens the JDK window directly;
  the one-entry drop-down is only for the keyboard.
* Find in Files (Ctrl+Shift+F): background search of the open folder (match case, whole word, regex, file filter).
* File tree, right click on a folder: "Clear Class Files" deletes the .class files lying directly in that folder (after a
  confirmation); folders inside it are not touched.
* Right-click menus of the bottom panel: Console = Clear, Stop, Copy, Hide; Terminal = Copy, Paste, New, Close, Hide
  ("Hide" collapses the bottom panel, the tab row stays).
* Suggestions only offer what can be written at the caret: classes of other project files only when that file has a
  `package` statement and this file is in that package or imports it (files without a package, even in the same folder,
  are not suggested); names used only after a dot (`t.start()`), locals of other methods and names declared below the
  caret are not suggested; members of a JDK superclass (`start()`, `run()` ...) only if the class really extends it.
  `sop` + Tab writes `System.out.println("");` with the caret between the quotes.
* Code completion: snippets (`sout`, `psvm`, `fori` ... then Tab), keywords, members of JDK types, and class names that
  are actually usable at that place (see "Code completion" below). Suggestions and syntax colours are computed on
  background threads, so typing never waits for them.
* Applets: a class that extends `Applet` / `JApplet` has no `main`, so Run opens it in NPJAVA's own applet viewer (the old
  `appletviewer` tool no longer exists): `init()` and `start()` are called, `stop()` when the window is minimized,
  `start()` again when it is restored, `stop()` and `destroy()` when it is closed. The size and the `param`s are read
  from the usual comment in the source (`<applet code="MyApplet" width=300 height=200></applet>`; 500x400 without it).
  The Applet API exists up to JDK 25 (it is removed in newer JDKs), and javac prints a "marked for removal" warning for it.
* Code folding: an arrow next to the line number of every `{ ... }` block and multi-line comment collapses it to
  `{...}` (click the arrow again, or the `{...}` chip, to open it). A block opens by itself when Find, a compile error
  or Go to line lands inside it.
* The file tree updates live (java.nio `WatchService`), no manual refresh needed.
* **New file** (Ctrl+N) asks for a name. `Main` creates `Main.java`; `com.example.Main` creates `com/example/Main.java`
  below the chosen location, with the `package` line already in the file.
* **Console input is inline**: while a program runs, type directly in the Console and press Enter (like a real
  terminal). Ctrl+D ends the input stream. There is no separate input box.
* **Terminal tab** (next to Console, Ctrl+Shift+`): an embedded `cmd.exe` that starts in the project folder and has the
  bundled JDK on PATH (`javac`, `java` work). Ctrl+C stops the running command, `cls` clears, `exit` closes the shell
  (Enter starts a new one). It uses pipes, not a full console, so full-screen programs (vim, ...) are not supported.
* Release combo = `javac --release`. Jars in `<project>\lib` join the classpath; more via Build > Build Options.
* Ctrl+N/O/S, Ctrl+Shift+O/S, Ctrl+F/H/G, Ctrl+Alt+L format, Ctrl+/ comment, Ctrl+Space complete word.

## Security
Programs you run execute with **your Windows user's full permissions** (files, network, processes). There is no sandbox.
Only run code you trust.

## Clean-machine verification (do this before distributing)
On a Windows VM with no JDK/JRE installed and no `JAVA_HOME`: install; start NPJAVA; the status bar must say
"JDK 21.x (bundled)"; run Hello World, a package example, a Scanner program, a compile error, and Stop on an endless loop.


## Terminal
The Terminal tab runs real shells (PowerShell, PowerShell 7, Command Prompt, Git Bash, WSL when installed) on a
pseudo terminal (ConPTY, via pty4j), drawn by `ui/PtyTerminal` and interpreted by `core/terminal/TerminalScreen`
(colors, cursor, history with arrow keys, Tab completion, Ctrl+C, full-screen programs). The project folder is the
start folder and the bundled JDK is first on PATH, so `javac` / `java` work. Ctrl+Shift+C / Ctrl+Shift+V (or Ctrl+C with a
selection, right click) copy and paste. If the native part cannot start, a basic pipe based prompt is used instead.

## Code completion
`core/completion` offers VS Code style suggestions. Class names are suggested **only when you can use them right there**:
* classes of the **same package** (and of the open file itself),
* classes the file **imports**: `import a.b.Foo;` and `import a.b.*;`,
* `java.lang` (`String`, `System`, `Math` ...),
* a short list of **common JDK classes** (`Scanner`, `List`, `ArrayList`, `Map` ...); accepting one adds its `import` line.

Classes of *other* packages of the open folder, and the many other JDK classes, are not suggested until they are imported.
The `import ...` line itself does complete them (JDK and project classes/packages), so type `import mod` and pick.
Besides classes: keywords, snippets (`sout`, `main`, `fori`, ...), members of JDK types and of your own classes after a dot,
methods and fields of the class you are in, and words already used in the file.

