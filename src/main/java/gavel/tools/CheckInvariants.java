package gavel.tools;

import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import gavel.server.db.Database;
import gavel.server.db.InvariantChecker;

/**
 * Command-line tool: checks every correctness rule ({@link InvariantChecker}) against the live
 * database and logs PASS or the list of broken rules. Exit code 0 means PASS, 1 means FAIL, so
 * it could also be used in a script. (The admin can run the same check from the app's menu.)
 */
public final class CheckInvariants {

	private static final Logger log = LoggerFactory.getLogger(CheckInvariants.class);

	public static void main(String[] args) throws Exception {
		try (Database db = Settings.openMainDatabase()) {
			System.exit(report(new InvariantChecker().check(db)) ? 0 : 1);
		}
	}

	/** Logs the result and returns true if there were no problems. Also used by BotLoadTest. */
	static boolean report(List<String> problems) {
		if (problems.isEmpty()) {
			log.info("PASS: all correctness rules hold");
			return true;
		}
		log.error("FAIL: {} problem(s)", problems.size());
		problems.forEach(p -> log.error("  {}", p));
		return false;
	}
}
