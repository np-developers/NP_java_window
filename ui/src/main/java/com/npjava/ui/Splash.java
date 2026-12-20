package com.npjava.ui;

import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.PauseTransition;
import javafx.animation.Timeline;
import javafx.event.EventHandler;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Label;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.text.Font;
import javafx.scene.text.FontWeight;
import javafx.util.Duration;

/**
 * Start screen, shown inside the (big) main window: the app logo in the middle and "NP Developer" typed out below
 * it. When the typing is done it fades away and the editor is there. A click or any key skips it.
 */
final class Splash {

    private static final String TEXT = "NP Developer";
    /** The whole text is typed in this time (milliseconds), whatever its length. */
    private static final int TYPING_MILLIS = 900;

    private Splash() {}

    /**
     * Puts the start screen on top of {@code host} (the window's root) and removes it again when finished. Dark mode:
     * dark screen with white text; light mode: white screen with black text.
     */
    static void play(StackPane host, Scene scene, boolean dark, Runnable onDone) {
        ImageView logo = new ImageView();
        var logoUrl = Splash.class.getResource("splash.png");
        if (logoUrl != null) {
            logo.setImage(new Image(logoUrl.toExternalForm()));
        }
        logo.setFitWidth(220);
        logo.setFitHeight(220);
        logo.setPreserveRatio(true);
        logo.setSmooth(true);

        Label typed = new Label("\u258C");
        typed.setFont(Font.font("Consolas", FontWeight.BOLD, 34));
        typed.setTextFill(dark ? Color.WHITE : Color.BLACK);
        // inline style beats the theme stylesheet, so the colour is the same whatever the theme does to labels
        typed.setStyle("-fx-text-fill: " + (dark ? "white" : "black") + ";");
        typed.setMinHeight(50);

        VBox box = new VBox(28, logo, typed);
        box.setAlignment(Pos.CENTER);
        StackPane overlay = new StackPane(box);
        overlay.setStyle("-fx-background-color: " + (dark ? "#16141c" : "#ffffff") + ";");
        overlay.setFocusTraversable(true);
        host.getChildren().add(overlay);
        overlay.requestFocus();

        final boolean[] finished = {false};
        final Object[] keyHandler = {null};
        Runnable finish = () -> {
            if (finished[0]) {
                return;
            }
            finished[0] = true;
            @SuppressWarnings("unchecked")
            EventHandler<KeyEvent> kh = (EventHandler<KeyEvent>) keyHandler[0];
            scene.removeEventFilter(KeyEvent.KEY_PRESSED, kh);
            FadeTransition out = new FadeTransition(Duration.millis(300), overlay);
            out.setToValue(0);
            out.setOnFinished(e -> {
                host.getChildren().remove(overlay);
                onDone.run();
            });
            out.play();
        };
        EventHandler<KeyEvent> kh = e -> {
            e.consume();            // keys must not reach the editor behind the start screen
            finish.run();
        };
        keyHandler[0] = kh;
        scene.addEventFilter(KeyEvent.KEY_PRESSED, kh);
        overlay.setOnMouseClicked(e -> finish.run());

        // typing with a blinking cursor
        int[] count = {0};
        boolean[] cursor = {true};
        Timeline typing = new Timeline();
        typing.setCycleCount(TEXT.length());
        typing.getKeyFrames().add(new KeyFrame(Duration.millis(TYPING_MILLIS / (double) TEXT.length()), e -> {
            count[0]++;
            typed.setText(TEXT.substring(0, count[0]) + "\u258C");
        }));
        typing.setOnFinished(e -> {
            Timeline blink = new Timeline(new KeyFrame(Duration.millis(230), ev -> {
                cursor[0] = !cursor[0];
                typed.setText(TEXT + (cursor[0] ? "\u258C" : " "));
            }));
            blink.setCycleCount(3);
            blink.setOnFinished(ev -> {
                PauseTransition pause = new PauseTransition(Duration.millis(200));
                pause.setOnFinished(x -> finish.run());
                pause.play();
            });
            blink.play();
        });
        PauseTransition start = new PauseTransition(Duration.millis(450));
        start.setOnFinished(e -> typing.play());
        start.play();
    }
}
