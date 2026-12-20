package com.npjava.ui;

import javafx.scene.Scene;
import javafx.scene.paint.Color;

final class Themes {
    private Themes() {}

    static void apply(Scene scene, boolean dark) {
        CompletionPopup.setDark(dark);
        PtyTerminal.setDark(dark);
        // the colour behind everything: no flash of the wrong colour while the window opens
        scene.setFill(Color.web(dark ? "#16141c" : "#ffffff"));
        scene.getStylesheets().setAll(url("common.css"), url(dark ? "dark.css" : "light.css"));
    }

    private static String url(String name) {
        return Themes.class.getResource(name).toExternalForm();
    }
}
