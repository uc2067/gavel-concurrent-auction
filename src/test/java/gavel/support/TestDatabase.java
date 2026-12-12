package gavel.support;

import org.junit.jupiter.api.Assumptions;

import gavel.server.db.Database;
import gavel.tools.Settings;

/**
 * Opens the MySQL test database named by {@code gavel.test.db-url} in application.properties
 * (default gavel_test). If MySQL is not running, the calling tests are SKIPPED rather than
 * failing, so the unit tests can still run on a machine without a database.
 */
public final class TestDatabase {

	private TestDatabase() {
	}

	public static String url() {
		return Settings.get("gavel.test.db-url",
				"jdbc:mysql://localhost:3306/gavel_test?allowPublicKeyRetrieval=true&useSSL=false");
	}

	public static Database open(int poolSize) {
		Database db = null;
		try {
			db = new Database(url(), Settings.get("gavel.db.user", "gavel"), Settings.get("gavel.db.password", "gavel"),
					poolSize);
			db.read(c -> c.isValid(2));
			return db;
		} catch (Exception | Error e) {
			if (db != null) {
				db.close();
			}
			Assumptions.abort("Test database not available (" + url() + "): " + e.getMessage());
			return null;   // not reached
		}
	}
}
