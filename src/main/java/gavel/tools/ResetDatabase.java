package gavel.tools;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import gavel.server.db.Database;

/**
 * Deletes ALL data and recreates empty tables. Stop the server first. The admin account is
 * created again the next time the server starts. Handy before a demo so the screens start clean.
 */
public final class ResetDatabase {

	private static final Logger log = LoggerFactory.getLogger(ResetDatabase.class);

	public static void main(String[] args) throws Exception {
		try (Database db = Settings.openMainDatabase()) {
			db.resetSchema();
			log.info("Database reset: all tables are empty. Start the server to recreate the admin.");
		}
	}
}
