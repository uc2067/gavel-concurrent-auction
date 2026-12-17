package gavel.client.ui;

import javafx.animation.FadeTransition;
import javafx.animation.Interpolator;
import javafx.animation.KeyFrame;
import javafx.animation.KeyValue;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.ScaleTransition;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.scene.Node;
import javafx.util.Duration;

/**
 * Small, reusable animations that make the client feel responsive: fade in, pulse, shake and
 * a short highlight.
 *
 * <h2>Why animations live in Java, not CSS</h2>
 * JavaFX CSS has no {@code transition} property like web CSS does, so it cannot animate a
 * change. Instead JavaFX has <b>Transition</b> classes (FadeTransition, ScaleTransition, ...)
 * that change one property of a node (opacity, scale, position) step by step over a duration.
 * They run on the JavaFX Application Thread, so they are safe to start from any UI code.
 *
 * <p>Every animation here is purely visual: it never changes any data, and all of them finish
 * in under a second.
 */
final class Motion {

	private Motion() {
	}

	/** Fades a node in while it slides up by {@code fromY} pixels (use 0 for a plain fade). */
	static void fadeIn(Node node, double fromY) {
		node.setOpacity(0);
		node.setTranslateY(fromY);
		FadeTransition fade = new FadeTransition(Duration.millis(220), node);
		fade.setToValue(1);
		TranslateTransition slide = new TranslateTransition(Duration.millis(220), node);
		slide.setToY(0);
		slide.setInterpolator(Interpolator.EASE_OUT);
		new ParallelTransition(fade, slide).play();
	}

	/** Grows a node by a few percent and back again: "look here, this changed". */
	static void pulse(Node node) {
		ScaleTransition grow = new ScaleTransition(Duration.millis(130), node);
		grow.setFromX(1);
		grow.setFromY(1);
		grow.setToX(1.06);
		grow.setToY(1.06);
		grow.setAutoReverse(true);   // grow, then shrink back
		grow.setCycleCount(2);
		grow.play();
	}

	/** Shakes a node left and right, like a "no" head shake. Used for a rejected bid or login. */
	static void shake(Node node) {
		Timeline shake = new Timeline(
				new KeyFrame(Duration.millis(0), new KeyValue(node.translateXProperty(), 0)),
				new KeyFrame(Duration.millis(60), new KeyValue(node.translateXProperty(), -8)),
				new KeyFrame(Duration.millis(120), new KeyValue(node.translateXProperty(), 8)),
				new KeyFrame(Duration.millis(180), new KeyValue(node.translateXProperty(), -5)),
				new KeyFrame(Duration.millis(240), new KeyValue(node.translateXProperty(), 5)),
				new KeyFrame(Duration.millis(300), new KeyValue(node.translateXProperty(), 0)));
		shake.play();
	}

	/**
	 * Adds a CSS style class for a moment and then removes it again, e.g. "flash" to tint a card
	 * when its price changes. The colours themselves are in gavel.css.
	 */
	static void highlight(Node node, String styleClass, Duration howLong) {
		if (!node.getStyleClass().contains(styleClass)) {
			node.getStyleClass().add(styleClass);
		}
		PauseTransition wait = new PauseTransition(howLong);
		wait.setOnFinished(e -> node.getStyleClass().remove(styleClass));
		wait.play();
	}
}
