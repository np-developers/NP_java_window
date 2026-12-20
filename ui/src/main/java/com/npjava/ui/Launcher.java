package com.npjava.ui;

import javafx.application.Application;

/**
 * Entry point. Deliberately does not extend {@link Application}: starting JavaFX through a separate launcher class
 * lets the app run from the plain classpath (jpackage, {@code gradlew :ui:run}) without a module path.
 */
public final class Launcher {
    private Launcher() {}

    public static void main(String[] args) {
        Application.launch(NpJavaApp.class, args);
    }
}
