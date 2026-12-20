# Third-party components

NPJAVA for Windows redistributes or links the following. Verify each license text against the exact versions you ship.

| Component | Use | License |
|---|---|---|
| Eclipse Temurin JDK 25 (bundled in `jdk/`) | `javac`, `java`, JDK runtime for user programs | GPL-2.0 with Classpath Exception. License files are in `jdk/legal/` and are shipped unmodified. |
| OpenJFX (JavaFX) 21 | UI toolkit | GPL-2.0 with Classpath Exception |
| RichTextFX 0.11.x (+ Flowless, ReactFX, UndoFX, WellBehavedFX) | Code editor component | BSD-2-Clause / GPL-2.0 with Classpath Exception (dual) |
| pty4j 0.12.x (+ purejavacomm) | Native pseudo terminal (ConPTY / winpty) for the integrated terminal; bundles small native helper binaries that it extracts to the temp folder at first use | EPL-1.0 |
| JetBrains Mono, IBM Plex Mono, Geist Mono, Red Hat Mono, DM Mono | Built-in code fonts (`ui/src/main/resources/com/npjava/ui/fonts`) | SIL Open Font License 1.1; each license text is next to its font files |
| JNA 5.x | Native access used by pty4j | LGPL-2.1 or Apache-2.0 (dual) |

No Eclipse JDT / ECJ, dx or Android code is included in the Windows distribution.
The licence of NPJAVA's own source code is for the project owner to choose; none is declared here.
