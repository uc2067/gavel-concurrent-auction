package gavel.client.ui;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;

import atlantafx.base.theme.Styles;
import gavel.client.GavelApi;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.PasswordField;
import javafx.scene.control.TextField;
import javafx.scene.control.TitledPane;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;

/**
 * The login and registration screen: a centred card with a "Log in / Create account" switch
 * and collapsible server settings (host and port of the Spring Boot server, 8080 by default).
 *
 * <h2>Never block the UI thread</h2>
 * Connecting, registering and logging in all wait for the network, and BCrypt makes login take
 * a noticeable moment on the server. If the JavaFX thread waited, the window would freeze. So
 * {@link #submit} chains the steps as CompletableFutures: {@code thenCompose} runs "log in"
 * only after "register" (if asked) has finished, and {@code whenComplete} hands the result back
 * to the UI thread with {@code Platform.runLater}, where it is safe to change labels or switch
 * to the main screen. While waiting, the button is disabled so a double click
 * cannot log in twice.
 *
 * <p>Small touches: the card fades up into place on open, shakes when something is wrong, and
 * a light/dark switch sits in the top-right corner.
 */
final class LoginView {

	private final GavelApp app;
	private final StackPane root;

	private final TextField host = new TextField();
	private final TextField port = new TextField();
	private final TextField username = new TextField();
	private final PasswordField password = new PasswordField();
	private final Button submit = new Button("Log in");
	private final Label message = new Label();
	private final ToggleButton loginTab = new ToggleButton("Log in");
	private final ToggleButton registerTab = new ToggleButton("Create account");
	private VBox card;

	LoginView(GavelApp app, String hostText, String portText) {
		this.app = app;
		host.setText(hostText);
		port.setText(portText);

		Label word = new Label("Gavel");
		word.getStyleClass().add("wordmark");
		Circle dot = new Circle(5);
		dot.getStyleClass().add("wordmark-dot");
		HBox brand = new HBox(6, word, dot);
		brand.setAlignment(Pos.BASELINE_LEFT);
		Label tagline = new Label("Live auctions, correct under pressure.");
		tagline.getStyleClass().add("tagline");

		ToggleGroup mode = new ToggleGroup();
		loginTab.setToggleGroup(mode);
		registerTab.setToggleGroup(mode);
		loginTab.getStyleClass().add(Styles.LEFT_PILL);
		registerTab.getStyleClass().add(Styles.RIGHT_PILL);
		loginTab.setMaxWidth(Double.MAX_VALUE);
		registerTab.setMaxWidth(Double.MAX_VALUE);
		HBox.setHgrow(loginTab, Priority.ALWAYS);
		HBox.setHgrow(registerTab, Priority.ALWAYS);
		loginTab.setSelected(true);
		mode.selectedToggleProperty().addListener((obs, old, now) -> {
			if (now == null) {
				old.setSelected(true);   // keep one side selected
				return;
			}
			submit.setText(now == loginTab ? "Log in" : "Create account");
			setMessage("", false);
		});
		HBox modes = new HBox(loginTab, registerTab);

		username.setId("username");
		username.setPromptText("e.g. alice");
		password.setId("password");
		password.setPromptText("At least 6 characters");
		submit.setId("submit");
		submit.getStyleClass().addAll(Styles.ACCENT, "primary-wide");
		submit.setDefaultButton(true);
		submit.setOnAction(e -> submit());
		message.getStyleClass().add("form-message");
		message.setMaxWidth(Double.MAX_VALUE);

		GridPane serverGrid = new GridPane();
		serverGrid.setHgap(10);
		serverGrid.setVgap(8);
		serverGrid.addRow(0, fieldLabel("HOST"), host);
		serverGrid.addRow(1, fieldLabel("PORT"), port);
		GridPane.setHgrow(host, Priority.ALWAYS);
		TitledPane server = new TitledPane("Server settings", serverGrid);
		server.setExpanded(false);
		server.setAnimated(false);
		server.getStyleClass().add(Styles.DENSE);

		card = new VBox(brand, tagline, modes,
				fieldLabel("USERNAME"), username,
				fieldLabel("PASSWORD"), password,
				submit, message, server);
		card.getStyleClass().add("login-card");
		VBox.setMargin(modes, new Insets(10, 0, 4, 0));
		VBox.setMargin(submit, new Insets(8, 0, 0, 0));
		card.setMaxWidth(400);
		card.setMaxHeight(VBox.USE_PREF_SIZE);

		// The light/dark switch sits in the top-right corner of the window.
		Node theme = app.themeSwitch();
		StackPane.setAlignment(theme, Pos.TOP_RIGHT);
		StackPane.setMargin(theme, new Insets(18, 22, 0, 0));

		root = new StackPane(card, theme);
		root.getStyleClass().add("login-bg");
		Motion.fadeIn(card, 14);   // the card glides up into place when the screen opens
		Platform.runLater(username::requestFocus);
	}

	Parent root() {
		return root;
	}

	private static Label fieldLabel(String text) {
		Label l = new Label(text);
		l.getStyleClass().add("field-label");
		return l;
	}

	/** Runs when the button (or Enter) is pressed: connect, register if needed, log in. */
	private void submit() {
		String user = username.getText().trim();
		String pass = password.getText();
		if (user.isEmpty() || pass.isEmpty()) {
			setMessage("Enter a username and password.", true);
			return;
		}
		boolean register = registerTab.isSelected();
		String h = host.getText().trim();
		int p;
		try {
			p = Integer.parseInt(port.getText().trim());
		} catch (NumberFormatException ex) {
			setMessage("Port must be a number.", true);
			return;
		}
		submit.setDisable(true);
		setMessage(register ? "Creating your account..." : "Logging in...", false);
		String baseUrl = "http://" + h + ":" + p;

		// Each step starts only when the previous one has finished, without blocking this thread:
		// (register, if asked) -> log in and open the live connection -> show the main screen.
		CompletableFuture<Void> first = register ? GavelApi.register(baseUrl, user, pass)
				: CompletableFuture.completedFuture(null);
		first.thenCompose(x -> GavelApi.login(baseUrl, user, pass))
				.whenComplete((api, err) -> Platform.runLater(() -> {
					submit.setDisable(false);
					if (err != null) {
						setMessage(errorText(err), true);
					} else {
						app.showMain(api, api.initialWallet(), h, p);
					}
				}));
	}

	private void setMessage(String text, boolean error) {
		message.setText(text);
		message.getStyleClass().setAll("label", "form-message", error ? "error" : "ok");
		if (error) {
			Motion.shake(card);   // a quick "no" so the problem is noticed
		}
	}

	/**
	 * Turns an exception from a network call into a short sentence for the user, unwrapping
	 * the CompletionException/ExecutionException wrappers that futures add.
	 */
	static String errorText(Throwable err) {
		Throwable t = err;
		while (t instanceof CompletionException && t.getCause() != null) {
			t = t.getCause();
		}
		return t.getMessage() == null ? t.toString() : t.getMessage();
	}
}
