plugins { `java-library` }

// The core module is deliberately free of JavaFX and of any third-party dependency.
// It talks to the JDK exclusively through external processes (javac / java).

val selfTest by tasks.registering(JavaExec::class) {
    group = "verification"
    description = "Runs the dependency-free core test suite against a real JDK (javac + java)."
    dependsOn(tasks.named("testClasses"))
    classpath = sourceSets["test"].runtimeClasspath
    mainClass.set("com.npjava.core.SelfTestMain")
    // The JDK that runs Gradle is used as the JDK under test unless -Pnpjava.jdk=<path> is given.
    systemProperty("npjava.jdk", (project.findProperty("npjava.jdk") as String?) ?: System.getProperty("java.home"))
    systemProperty("npjava.projectDir", rootProject.projectDir.absolutePath)
}
tasks.named("check") { dependsOn(selfTest) }
