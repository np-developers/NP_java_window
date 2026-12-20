package com.npjava.ui;

import javafx.scene.Group;
import javafx.scene.Node;
import javafx.scene.layout.StackPane;
import javafx.scene.paint.Color;
import javafx.scene.shape.FillRule;
import javafx.scene.shape.SVGPath;
import javafx.scene.transform.Scale;
import javafx.scene.transform.Translate;

import java.nio.file.Files;
import java.nio.file.Path;

/** Small vector icons for the file tree, the editor tabs and the breadcrumb bar. */
final class Icons {

    // The Java cup (steam + cup and saucer), from the supplied java.xml vector (16 x 16 view box).
    private static final String STEAM = "M9.26,4.498c0.333,1.31 -1.173,1.706 -1.716,2.522 -0.37,0.556 0.182,1.154 0.934,1.832 -0.293,-0.663 -1.288,-1.243 0,-2.26 1.607,-1.27 0.783,-2.094 0.783,-2.094z M10.255,6.119s-2.717,0.679 -1.42,2.174c0.384,0.44 -0.1,0.837 -0.1,0.837s0.972,-0.501 0.526,-1.13c-0.417,-0.586 -0.737,-0.877 0.994,-1.88z";
    private static final String CUP = "M10.736,8.79a0.9,0.9 0,0 0,-0.3 0.054c-0.084,0.03 -0.128,0.098 -0.128,0.098s0.053,-0.021 0.17,-0.046c0.481,-0.1 1.17,0.643 -0.32,1.417 -0.006,0.019 -0.03,0.04 -0.03,0.04 1.772,-0.466 1.386,-1.564 0.608,-1.563m-3.19,0.076a2.8,2.8 0,0 0,-1.225 0.296c-0.814,0.394 2.016,0.574 3.48,0.188 0.153,-0.104 0.363,-0.194 0.363,-0.194s-0.599,0.107 -1.196,0.157c-0.73,0.062 -1.515,0.074 -1.908,0.021 -0.932,-0.125 0.51,-0.467 0.51,-0.467l-0.025,-0.001z M7.235,9.767c-1.344,0.446 0.748,0.952 2.626,0.403 -0.2,-0.07 -0.326,-0.2 -0.326,-0.2 -0.918,0.178 -1.449,0.172 -2.12,0.103 -0.52,-0.054 -0.18,-0.306 -0.18,-0.306 m0.19,0.87c-1.22,0.34 0.742,1.044 2.296,0.379 -0.254,-0.1 -0.437,-0.213 -0.437,-0.213 -0.693,0.13 -1.014,0.14 -1.643,0.07 -0.52,-0.06 -0.216,-0.237 -0.216,-0.237z M6.577,11.212c-0.548,0.017 -1.62,0.51 -0.64,0.669 3.168,0.513 5.775,-0.231 4.954,-0.602 0,0 0.224,0.185 -0.248,0.328 -0.896,0.272 -3.733,0.354 -4.52,0.01 -0.283,-0.122 0.248,-0.293 0.415,-0.33 0.174,-0.037 0.273,-0.03 0.273,-0.03 -0.049,-0.035 -0.133,-0.048 -0.234,-0.045 m4.817,0.471s-0.1,0.256 -1.182,0.46c-1.22,0.23 -2.725,0.203 -3.617,0.056 0,0 0.183,0.15 1.122,0.211 1.43,0.092 3.625,-0.05 3.677,-0.727";

    private static final String FOLDER = "M1 3.5C1 2.7 1.7 2 2.5 2H6l1.5 1.5H13.5C14.3 3.5 15 4.2 15 5V12.5C15 13.3 14.3 14 13.5 14H2.5C1.7 14 1 13.3 1 12.5Z";
    private static final String FILE = "M3.5 1.5H9.5L13 5V14C13 14.3 12.8 14.5 12.5 14.5H3.5C3.2 14.5 3 14.3 3 14V2C3 1.7 3.2 1.5 3.5 1.5Z";

    private Icons() {}

    /** The Java cup, in the original red and blue. */
    static Node java(double size) {
        return cup(size, Color.web("#dd4f37"), Color.web("#2196F3"));
    }

    /** A compiled .class file: the same cup, muted. */
    static Node classFile(double size) {
        return cup(size, Color.web("#8b86a0"), Color.web("#8b86a0"));
    }

    /** The folder colour comes from the theme (-npj-folder in dark.css / light.css, rule .folder-icon in common.css). */
    static Node folder(double size) {
        SVGPath p = new SVGPath();
        p.setContent(FOLDER);
        p.setFillRule(FillRule.EVEN_ODD);
        p.getStyleClass().add("folder-icon");
        p.getTransforms().add(new Scale(size / 16.0, size / 16.0, 0, 0));
        return box(new Group(p), size);
    }

    static Node file(double size) {
        return single(FILE, Color.web("#8b86a0"), size);
    }

    static Node forName(String name, boolean directory, double size) {
        if (directory) {
            return folder(size);
        }
        String n = name.toLowerCase();
        if (n.endsWith(".java")) {
            return java(size);
        }
        if (n.endsWith(".class")) {
            return classFile(size);
        }
        return file(size);
    }

    static Node forPath(Path p, double size) {
        return forName(p.getFileName() == null ? p.toString() : p.getFileName().toString(), Files.isDirectory(p), size);
    }

    private static Node cup(double size, Color steam, Color cup) {
        SVGPath s = path(STEAM, steam);
        SVGPath c = path(CUP, cup);
        Group g = new Group(s, c);
        double k = size / 16.0;
        // same placement as in the vector: scale 1.7 around (8,8), then move by (-0.9,-1.1); finally scale to the size
        g.getTransforms().addAll(new Scale(k, k, 0, 0), new Translate(-0.9, -1.1), new Scale(1.7, 1.7, 8, 8));
        return box(new Group(g), size);
    }

    private static Node single(String data, Color color, double size) {
        SVGPath p = path(data, color);
        double k = size / 16.0;
        p.getTransforms().add(new Scale(k, k, 0, 0));
        return box(new Group(p), size);
    }

    private static SVGPath path(String data, Color fill) {
        SVGPath p = new SVGPath();
        p.setContent(data);
        p.setFillRule(FillRule.EVEN_ODD);
        p.setFill(fill);
        return p;
    }

    private static Node box(Node content, double size) {
        StackPane box = new StackPane(content);
        box.setMinSize(size, size);
        box.setPrefSize(size, size);
        box.setMaxSize(size, size);
        box.setMouseTransparent(true);
        return box;
    }
}
