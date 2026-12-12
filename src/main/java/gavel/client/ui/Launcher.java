package gavel.client.ui;

/**
 * <b>Run THIS class</b> (Run As &gt; Java Application) to start the desktop client.
 *
 * <p>Why not run {@link GavelApp} directly? When JavaFX is loaded from Maven jars on the normal
 * class path (rather than as Java modules), the Java launcher refuses to start a main class
 * that itself extends {@code javafx.application.Application} ("JavaFX runtime components are
 * missing"). A plain class that calls {@code Application.launch(...)} avoids that check.
 * This is a well-known JavaFX work-around, not something specific to Gavel.
 */
public final class Launcher {

	public static void main(String[] args) {
		javafx.application.Application.launch(GavelApp.class, args);
	}
}
