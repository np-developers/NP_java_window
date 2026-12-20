plugins {
    application
}

val javafxVersion = "21.0.5"
val richTextFxVersion = "0.11.3"

val osName = System.getProperty("os.name").lowercase()
val osArch = System.getProperty("os.arch").lowercase()
val fxPlatform = when {
    osName.contains("win") -> "win"
    osName.contains("mac") -> if (osArch.contains("aarch64") || osArch.contains("arm")) "mac-aarch64" else "mac"
    else -> "linux"
}

repositories {
    mavenCentral()
    // pty4j (native pseudo terminal) is also published here; used if Maven Central does not have the version.
    maven("https://packages.jetbrains.team/maven/p/ij/intellij-dependencies")
}

dependencies {
    implementation(project(":core"))
    // The classifier is required: the plain JavaFX jars on Maven Central have no classes in them.
    implementation("org.openjfx:javafx-base:$javafxVersion:$fxPlatform")
    implementation("org.openjfx:javafx-graphics:$javafxVersion:$fxPlatform")
    implementation("org.openjfx:javafx-controls:$javafxVersion:$fxPlatform")
    implementation("org.fxmisc.richtext:richtextfx:$richTextFxVersion")
    // Real terminal: ConPTY on Windows (shell runs on a pseudo terminal, output interpreted by core.terminal).
    implementation("org.jetbrains.pty4j:pty4j:0.12.13")
}

base { archivesName.set("npjava") }

application {
    applicationName = "npjava"
    mainClass.set("com.npjava.ui.Launcher")
    applicationDefaultJvmArgs = listOf("-Dfile.encoding=UTF-8")
}
