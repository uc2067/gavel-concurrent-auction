package gavel.client.ui;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import atlantafx.base.theme.PrimerDark;
import atlantafx.base.theme.PrimerLight;
import gavel.client.GavelApi;
import gavel.common.WalletView;
import javafx.application.Application;
import javafx.scene.Parent;
import javafx.scene.Scene;
import javafx.stage.Stage;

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
 * AtlantaFX supplies a modern base theme (PrimerDark or PrimerLight, switchable at run time) and
 * {@code gavel.css} adds Gavel's own styles (cards, pills, the bid box) on top.
 */
public class GavelApp extends Application {

	private static final Logger log = LoggerFactory.getLogger(GavelApp.class);

	/** Our stylesheet. getResource is relative to this class's package: gavel/desktop/gavel.css. */
	static final String CSS = GavelApp.class.getResource("gavel.css").toExternalForm();

	private Stage stage;
	private Scene scene;
	private MainView mainView;
	private boolean dark = true;

	public static void main(String[] args) {
		launch(args);
	}

	/** Called by JavaFX on the UI thread once the toolkit is ready. Shows the login screen. */
	@Override
	public void start(Stage primaryStage) {
		this.stage = primaryStage;
		applyTheme();
		stage.setTitle("Gavel");
		stage.setMinWidth(1000);
		stage.setMinHeight(660);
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

	boolean isDark() {
		return dark;
	}

	/** Switches between dark and light; every open node restyles itself immediately. */
	void toggleTheme() {
		dark = !dark;
		applyTheme();
	}

	private void applyTheme() {
		Application.setUserAgentStylesheet(dark ? new PrimerDark().getUserAgentStylesheet()
				: new PrimerLight().getUserAgentStylesheet());
	}

	Stage stage() {
		return stage;
	}
}
