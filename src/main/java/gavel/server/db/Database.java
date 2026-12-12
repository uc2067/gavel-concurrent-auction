package gavel.server.db;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

/**
 * The connection pool, plus the one method every write in Gavel goes through:
 * {@link #inTransaction(Work)}.
 *
 * <h2>Why a connection pool (HikariCP)?</h2>
 * Opening a MySQL connection takes a network round trip, authentication and
 * server-side set-up, which costs milliseconds. Gavel handles many requests per second from
 * many threads, so it keeps a fixed set of open connections (the pool) and lends one to a
 * thread for the length of one unit of work. {@code getConnection()} borrows one;
 * {@code close()} on it gives it back to the pool instead of really closing it.
 * The pool size also limits how many transactions run at the same time.
 *
 * <h2>Why transactions?</h2>
 * A bid changes up to five rows (the auction, two wallets, the bid, ledger lines). Either all
 * of those changes must happen or none of them; a half-applied bid would lose or create money.
 * A database transaction gives exactly that ("atomicity"): changes become visible to others
 * only at COMMIT, and ROLLBACK undoes everything since the start.
 *
 * <h2>The Work interface (a lambda)</h2>
 * Callers pass the body of the transaction as a lambda, for example
 * {@code db.inTransaction(c -> users.insert(c, ...))}. This class owns the boring, error-prone
 * part (borrow connection, begin, commit or roll back, give connection back, retry) so no
 * caller can forget a step. This is the "template method" idea done with a functional interface.
 *
 * <h2>Why not Spring's {@code @Transactional}?</h2>
 * It would also work, but it hides the begin/commit/rollback and the deadlock retry behind a
 * proxy. Gavel's whole point is correctness under concurrency, so this one class shows every
 * step explicitly. Spring still creates and closes it (it is a bean, see ServerConfig).
 *
 * <h2>MySQL settings used</h2>
 * <ul>
 *   <li><b>READ COMMITTED isolation.</b> MySQL's default (REPEATABLE READ) also locks the
 *       "gaps" between index entries, which can make unrelated inserts wait for each other and
 *       even deadlock. Gavel takes every lock it needs explicitly with {@code SELECT ... FOR
 *       UPDATE}, so it only needs row locks, and READ COMMITTED gives exactly that.</li>
 *   <li>MySQL reports a deadlock as error 1213 (SQLState 40001) and a lock wait timeout as
 *       error 1205. Both mean "this transaction was rolled back, try again".</li>
 * </ul>
 */
public final class Database implements AutoCloseable {

	private static final Logger log = LoggerFactory.getLogger(Database.class);

	/** How many times a transaction is tried in total when MySQL reports a deadlock. */
	private static final int MAX_ATTEMPTS = 5;

	private final HikariDataSource dataSource;

	/**
	 * Counts how many times a transaction had to be retried after a deadlock or serialization
	 * failure. The concurrency tests assert this stays at 0: that is the evidence that Gavel's
	 * fixed lock order really prevents deadlocks instead of just recovering from them.
	 * AtomicLong because many threads increment it at once.
	 */
	private final AtomicLong retries = new AtomicLong();

	/**
	 * Creates the pool. No connection is used yet; Hikari opens them in the background.
	 *
	 * @param url      JDBC URL, e.g. jdbc:mysql://localhost:3306/gavel
	 * @param user     database user
	 * @param password database password
	 * @param poolSize maximum number of open connections
	 */
	public Database(String url, String user, String password, int poolSize) {
		HikariConfig cfg = new HikariConfig();
		cfg.setJdbcUrl(url);
		cfg.setUsername(user);
		cfg.setPassword(password);
		cfg.setMaximumPoolSize(poolSize);
		cfg.setPoolName("gavel");
		// Row locks only, no gap locks (see the class comment).
		cfg.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
		dataSource = new HikariDataSource(cfg);
		log.info("Connected to {} (pool size {})", url, poolSize);
	}

	/**
	 * One unit of database work that runs on a single connection.
	 * {@code @FunctionalInterface} means it has exactly one abstract method, so a lambda
	 * {@code c -> ...} can be used wherever a Work is expected.
	 *
	 * @param <T> what the work returns (use Void / null if nothing)
	 */
	@FunctionalInterface
	public interface Work<T> {
		T run(Connection c) throws SQLException;
	}

	/**
	 * Runs {@code work} inside one transaction.
	 * <ul>
	 *   <li>If the work returns normally, the transaction is COMMITTED and the result returned.</li>
	 *   <li>If it throws (an SQLException, or a RuntimeException such as a
	 *       {@code ServiceException} for "bid too low"), the transaction is ROLLED BACK and the
	 *       same exception is passed on to the caller unchanged.</li>
	 *   <li>If MySQL rolled the transaction back because of a deadlock (error 1213) or a lock
	 *       wait timeout (error 1205), the whole work is run again from the start, up to
	 *       {@link #MAX_ATTEMPTS} times. Retrying is safe because a rolled-back transaction left
	 *       no trace.</li>
	 * </ul>
	 *
	 * <p>Important: because the work may run more than once, it must not have side effects
	 * outside the database (such as sending events). Gavel only publishes events after this
	 * method has returned, i.e. after the commit.
	 */
	public <T> T inTransaction(Work<T> work) throws SQLException {
		int attempt = 0;
		while (true) {
			attempt++;
			// try-with-resources: the connection goes back to the pool even if something throws.
			try (Connection c = dataSource.getConnection()) {
				c.setAutoCommit(false);   // start a transaction: nothing is visible to others until commit()
				try {
					T result = work.run(c);
					c.commit();
					return result;
				} catch (SQLException | RuntimeException e) {
					c.rollback();         // undo every change made by this attempt
					throw e;
				} finally {
					c.setAutoCommit(true); // leave the pooled connection in its normal state
				}
			} catch (SQLException e) {
				if (isRetryable(e) && attempt < MAX_ATTEMPTS) {
					retries.incrementAndGet();
					log.warn("Transaction retried after {} (SQLState {}), attempt {}", e.getMessage(), e.getSQLState(), attempt);
					continue;
				}
				throw e;
			}
		}
	}

	/**
	 * Runs read-only work without an explicit transaction (auto-commit mode). Each SELECT sees
	 * a consistent snapshot of committed data, which is all a read needs. No locks are taken.
	 */
	public <T> T read(Work<T> work) throws SQLException {
		try (Connection c = dataSource.getConnection()) {
			return work.run(c);
		}
	}

	/** MySQL error 1213 = deadlock (SQLState 40001), 1205 = lock wait timeout. Both mean "try again". */
	private static boolean isRetryable(SQLException e) {
		return e.getErrorCode() == 1213 || e.getErrorCode() == 1205 || "40001".equals(e.getSQLState());
	}

	/** How many transactions had to be retried since this pool was created. */
	public long retryCount() {
		return retries.get();
	}

	/** Creates the tables from schema.sql if they do not exist yet. Safe to run on every start. */
	public void applySchema() throws SQLException {
		runScript(loadSchema());
	}

	/** Drops every Gavel table and creates them again, empty. Used by tests and ResetDatabase. */
	public void resetSchema() throws SQLException {
		// Foreign-key checks are switched off for this one connection so the tables can be dropped
		// in any order, then switched back on.
		runScript("SET FOREIGN_KEY_CHECKS = 0;\nDROP TABLE IF EXISTS ledger, bids, auctions, users;\n"
				+ "SET FOREIGN_KEY_CHECKS = 1;\n" + loadSchema());
	}

	/**
	 * Runs a script statement by statement on one connection. The MySQL driver runs only one
	 * statement per execute() call (unless "allowMultiQueries" is switched on, which we avoid
	 * because it makes SQL injection more dangerous), so the script is split at each ";".
	 * Comment lines are removed first, because a comment may itself contain a ";".
	 */
	private void runScript(String script) throws SQLException {
		try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
			for (String sql : statements(script)) {
				s.execute(sql);
			}
		}
	}

	/** Splits a script into statements: drops "--" comment lines, then cuts at each ";". */
	static List<String> statements(String script) {
		StringBuilder noComments = new StringBuilder();
		for (String line : script.split("\\R")) {   // \R = any line break
			if (!line.strip().startsWith("--")) {
				noComments.append(line).append('\n');
			}
		}
		List<String> out = new ArrayList<>();
		for (String part : noComments.toString().split(";")) {
			if (!part.isBlank()) {
				out.add(part.strip());
			}
		}
		return out;
	}

	/** Reads schema.sql from the classpath (it lives in src/main/resources). */
	private static String loadSchema() {
		try (InputStream in = Database.class.getResourceAsStream("/schema.sql")) {
			if (in == null) {
				throw new IllegalStateException("schema.sql not found on the classpath");
			}
			return new String(in.readAllBytes(), StandardCharsets.UTF_8);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	/** Closes every pooled connection. Call once when the program stops. */
	@Override
	public void close() {
		dataSource.close();
	}
}
