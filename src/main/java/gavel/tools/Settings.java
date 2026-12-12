package gavel.tools;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;

import gavel.server.db.Database;

/**
 * Lets the command-line tools (and the tests) read the same {@code application.properties} the
 * Spring Boot server uses, without starting Spring. The tools are small programs that run on
 * their own, so they read the file with plain {@link Properties}.
 *
 * <p>A Java system property with the same name wins, for example
 * {@code -Dgavel.db.url=jdbc:mysql://otherhost:3306/gavel}.
 */
public final class Settings {

	private static final Properties FILE = load();

	private Settings() {
	}

	private static Properties load() {
		Properties p = new Properties();
		try (InputStream in = Settings.class.getResourceAsStream("/application.properties")) {
			if (in != null) {
				p.load(in);
			}
		} catch (IOException e) {
			throw new IllegalStateException("Could not read application.properties", e);
		}
		return p;
	}

	/** A setting: system property first, then application.properties, then the default. */
	public static String get(String key, String defaultValue) {
		String v = System.getProperty(key, FILE.getProperty(key));
		return v == null || v.isBlank() ? defaultValue : v.trim();
	}

	/** Opens a small pool to the main database named in application.properties. */
	public static Database openMainDatabase() {
		return new Database(get("gavel.db.url", "jdbc:mysql://localhost:3306/gavel"),
				get("gavel.db.user", "gavel"), get("gavel.db.password", "gavel"), 2);
	}

	/** The server's base URL, e.g. http://localhost:8080 (from server.port). */
	public static String serverUrl() {
		return "http://localhost:" + get("server.port", "8080");
	}
}
