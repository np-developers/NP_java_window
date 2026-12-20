package com.npjava.ui;

import com.npjava.core.settings.AppSettings;
import javafx.application.Application;
import javafx.stage.Stage;

/** JavaFX application class. Loads settings, opens the main window (it starts with the start screen). */
public final class NpJavaApp extends Application {

    @Override
    public void start(Stage stage) {
        AppSettings settings = AppSettings.load();
        new MainWindow(stage, settings).show();   // the start screen plays inside the main window
    }
}
