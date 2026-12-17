package gavel.client.ui;

import java.util.prefs.Preferences;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import atlantafx.base.controls.ToggleSwitch;
import atlantafx.base.theme.CupertinoDark;
import atlantafx.base.theme.CupertinoLight;
import gavel.client.GavelApi;
import gavel.common.WalletView;
import javafx.animation.FadeTransition;
import javafx.application.Application;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;
import javafx.util.Duration;

/**
 * The JavaFX desktop client: owns the window and switches between the login screen and the
 * main auction screen. Start it with {@link Launcher}.
 *
 * <h2>JavaFX in two sentences</h2>
 * A {@link Stage} is a window; a {@link Scene} is the content of that window, a tree of UI nodes
 * whose top node is the "root". To change screens we keep one Scene and swap its root
 * ({@link #setRoot}), which keeps the window size and position.
 *
 * <h2>The JavaFX Application Thread</h2>
 * JavaFX calls {@link #start} on its own UI thread, and every change to on-screen nodes must
 * happen on that thread. Network answers arrive on other threads (see GavelApi), so the
 * views hand UI updates back with {@code Platform.runLater(...)}.
 *
 * <h2>Look and feel</h2>
 * AtlantaFX supplies a clean, Mac-like base theme (CupertinoLight or CupertinoDark) and
 * {@code gavel.css} adds Gavel's own styles (cards, pills, the bid box) on top.
 *
 * <h2>Light / dark toggle</h2>
 * The choice is one {@link BooleanProperty}, {@link #darkProperty}. Every on-screen switch made
 * by {@link #themeSwitch()} is bound to it, so flipping any switch flips them all. A listener
 * then swaps the AtlantaFX theme and saves the choice with {@link Preferences}, Java's built-in
 * per-user settings store (on a Mac it ends up in ~/Library/Preferences), so the app opens in
 * the same mode next time.
 */
public class GavelApp extends Application {

	private static final Logger log = LoggerFactory.getLogger(GavelApp.class);

	/** Our stylesheet. getResource is relative to this class's package: gavel/client/ui/gavel.css. */
	static final String CSS = GavelApp.class.getResource("gavel.css").toExternalForm();

	/** Where the light/dark choice is remembered between runs. */
	private static final Preferences PREFS = Preferences.userNodeForPackage(GavelApp.class);
	private static final String PREF_DARK = "darkMode";

	private Stage stage;
	private Scene scene;
	private MainView mainView;
	/** true = dark mode. Starts with the saved choice (dark if nothing was saved yet). */
	private final BooleanProperty dark = new SimpleBooleanProperty(PREFS.getBoolean(PREF_DARK, true));

	public static void main(String[] args) {
		launch(args);
	}

	/** Called by JavaFX on the UI thread once the toolkit is ready. Shows the login screen. */
	@Override
	public void start(Stage primaryStage) {
		this.stage = primaryStage;
		applyTheme();
		// Whenever the mode changes (from any switch): fade over, restyle, and remember it.
		dark.addListener((obs, wasDark, isDark) -> {
			crossFade();
			applyTheme();
			PREFS.putBoolean(PREF_DARK, isDark);
		});
		stage.setTitle("Gavel");
		stage.setMinWidth(560);   // small enough to tile two windows side by side
		stage.setMinHeight(600);
		showLogin("localhost", "8080");
		stage.show();
		log.info("Gavel client started");
	}

	/** Called by JavaFX when the window closes: disconnect cleanly and stop timers. */
	@Override
	public void stop() {
		if (mainView != null) {
			mainView.shutdown();
		}
	}

	/** Shows the login screen (also used after logout or a lost connection). */
	void showLogin(String host, String port) {
		if (mainView != null) {
			mainView.shutdown();
			mainView = null;
		}
		stage.setTitle("Gavel");
		setRoot(new LoginView(this, host, port).root());
	}

	/** Shows the main auction screen after a successful login on {@code conn}. */
	void showMain(GavelApi conn, WalletView wallet, String host, int port) {
		mainView = new MainView(this, conn, wallet, host, port);
		stage.setTitle("Gavel  -  " + wallet.username);
		setRoot(mainView.root());
		log.info("Logged in as {} ({})", wallet.username, wallet.role);
	}

	/** Creates the Scene the first time, afterwards only swaps its root node. */
	private void setRoot(Parent root) {
		if (scene == null) {
			scene = new Scene(root, 1200, 780);
			scene.getStylesheets().add(CSS);
			stage.setScene(scene);
		} else {
			scene.setRoot(root);
		}
	}

	BooleanProperty darkProperty() {
		return dark;
	}

	/**
	 * A small "Dark mode" on/off switch for any screen. It is bound both ways to
	 * {@link #darkProperty}, so all switches (login screen, app bar) always agree.
	 */
	Node themeSwitch() {
		ToggleSwitch toggle = new ToggleSwitch("Dark mode");
		toggle.getStyleClass().add("theme-switch");
		toggle.selectedProperty().bindBidirectional(dark);
		return toggle;
	}

	/** Loads the AtlantaFX base theme for the current mode; every node restyles immediately. */
	private void applyTheme() {
		Application.setUserAgentStylesheet(dark.get() ? new CupertinoDark().getUserAgentStylesheet()
				: new CupertinoLight().getUserAgentStylesheet());
	}

	/**
	 * A soft cross-fade between the two themes: takes a picture of the window as it looks now,
	 * lays it on top, and fades that picture out while the new colours show underneath.
	 */
	private void crossFade() {
		if (scene == null || !(scene.getRoot() instanceof StackPane pane)) {
			return;
		}
		ImageView picture = new ImageView(scene.snapshot(null));
		picture.setManaged(false);          // do not take part in layout, just sit at the top-left
		picture.setMouseTransparent(true);  // clicks go through to the real UI
		pane.getChildren().add(picture);
		FadeTransition fade = new FadeTransition(Duration.millis(280), picture);
		fade.setToValue(0);
		fade.setOnFinished(e -> pane.getChildren().remove(picture));
		fade.play();
	}

	Stage stage() {
		return stage;
	}
}
