package gavel.server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.stereotype.Repository;

/**
 * SQL for the {@code users} table: accounts and wallets.
 *
 * <p>{@code @Repository} marks this as a data-access class, so Spring creates one instance and
 * injects it wherever a UserDao is needed. It has no state, so one shared instance is safe for
 * every thread. (Tests simply write {@code new UserDao()}.)
 *
 * <h2>Row locks: SELECT ... FOR UPDATE</h2>
 * The "lock" methods add {@code FOR UPDATE} to the query. MySQL (InnoDB) then locks the returned
 * rows until the current transaction commits or rolls back. Any other transaction that tries to
 * lock or update the same row <b>waits</b> at that point. This is what turns "read balance,
 * check it, write new balance" into one indivisible step: nobody else can change the balance
 * between our read and our write, so no update is ever lost.
 *
 * <p>Without the lock, two deposits of $10 running at the same time could both read $100 and
 * both write $110, and $10 would vanish (a "lost update"). The unsafe demo mode shows exactly that.
 */
@Repository
public class UserDao {

	private static final String COLUMNS =
			"id, username, password_hash, role, suspended, balance_cents, held_cents";

	/**
	 * Creates a user and returns the new id. MySQL generates the id (AUTO_INCREMENT);
	 * {@code RETURN_GENERATED_KEYS} asks the driver to hand it back. A duplicate username makes
	 * MySQL throw error 1062 (duplicate entry), which AuthService turns into a friendly message.
	 */
	public long insert(Connection c, String username, String passwordHash, String role) throws SQLException {
		String sql = "INSERT INTO users (username, password_hash, role) VALUES (?, ?, ?)";
		try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			ps.setString(1, username);
			ps.setString(2, passwordHash);
			ps.setString(3, role);
			ps.executeUpdate();
			try (ResultSet keys = ps.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	/** Finds a user by login name without locking, or returns null. */
	public UserRow findByUsername(Connection c, String username) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM users WHERE username = ?")) {
			ps.setString(1, username);
			return one(ps);
		}
	}

	/** Finds a user by id without locking, or returns null. */
	public UserRow findById(Connection c, long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM users WHERE id = ?")) {
			ps.setLong(1, id);
			return one(ps);
		}
	}

	/** Locks one user row until the transaction ends (used by deposits). */
	public UserRow lockById(Connection c, long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT " + COLUMNS + " FROM users WHERE id = ? FOR UPDATE")) {
			ps.setLong(1, id);
			return one(ps);
		}
	}

	/**
	 * Locks several user rows, <b>always in ascending id order</b> ({@code ORDER BY id FOR UPDATE}).
	 *
	 * <p><b>Why the order matters (deadlock prevention):</b> suppose transaction T1 locks user 5
	 * then wants user 9, while T2 locks user 9 then wants user 5. Each waits for the other
	 * forever: a deadlock. If every transaction locks users in the same order (smallest id
	 * first), T2 would also ask for 5 first and simply wait behind T1, so a cycle can never
	 * form. Gavel's full rule is: auction row first, then users by ascending id.
	 *
	 * <p>InnoDB locks rows in the order it reads them; reading the primary key with
	 * {@code ORDER BY id} reads (and so locks) them smallest id first.
	 *
	 * @param ids the user ids to lock
	 * @return the locked rows, keyed by id
	 */
	public Map<Long, UserRow> lockByIds(Connection c, Collection<Long> ids) throws SQLException {
		return many(c, ids, " ORDER BY id FOR UPDATE");
	}

	/** Same query without locking. Only the deliberately unsafe demo mode uses this. */
	public Map<Long, UserRow> findByIds(Connection c, Collection<Long> ids) throws SQLException {
		return many(c, ids, " ORDER BY id");
	}

	/**
	 * Writes new absolute balance and held amounts. Callers compute the new values from a row
	 * they locked earlier in the same transaction, so the values cannot be stale. The CHECK
	 * constraints in schema.sql refuse negative amounts as a last line of defence.
	 */
	public void updateMoney(Connection c, long id, long balanceCents, long heldCents) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"UPDATE users SET balance_cents = ?, held_cents = ? WHERE id = ?")) {
			ps.setLong(1, balanceCents);
			ps.setLong(2, heldCents);
			ps.setLong(3, id);
			ps.executeUpdate();
		}
	}

	/** Suspends or un-suspends a user. Returns false if no such username exists. */
	public boolean setSuspended(Connection c, String username, boolean suspended) throws SQLException {
		// The MySQL driver reports rows MATCHED by the WHERE clause (not only rows that really
		// changed), so suspending an already suspended user still returns 1, meaning "user found".
		try (PreparedStatement ps = c.prepareStatement("UPDATE users SET suspended = ? WHERE username = ?")) {
			ps.setBoolean(1, suspended);
			ps.setString(2, username);
			return ps.executeUpdate() == 1;
		}
	}

	/** True if at least one ADMIN account exists (checked on start-up). */
	public boolean adminExists(Connection c) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement("SELECT 1 FROM users WHERE role = 'ADMIN' LIMIT 1");
				ResultSet rs = ps.executeQuery()) {
			return rs.next();
		}
	}

	/**
	 * Runs "SELECT ... WHERE id IN (?, ?, ?)" for a list of ids. JDBC cannot bind a whole Java list
	 * to one "?", so we write one "?" per id and bind each value separately. Only question marks
	 * are added to the SQL text, never the values themselves, so this is still injection-safe.
	 */
	private Map<Long, UserRow> many(Connection c, Collection<Long> ids, String tail) throws SQLException {
		String marks = String.join(", ", Collections.nCopies(ids.size(), "?"));
		String sql = "SELECT " + COLUMNS + " FROM users WHERE id IN (" + marks + ")" + tail;
		try (PreparedStatement ps = c.prepareStatement(sql)) {
			int i = 1;
			for (long id : ids) {
				ps.setLong(i++, id);
			}
			Map<Long, UserRow> result = new LinkedHashMap<>();   // keeps the query's id order
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					UserRow u = map(rs);
					result.put(u.id, u);
				}
			}
			return result;
		}
	}

	private UserRow one(PreparedStatement ps) throws SQLException {
		try (ResultSet rs = ps.executeQuery()) {
			return rs.next() ? map(rs) : null;
		}
	}

	/** Turns the current ResultSet row into a UserRow. */
	private UserRow map(ResultSet rs) throws SQLException {
		return new UserRow(rs.getLong("id"), rs.getString("username"), rs.getString("password_hash"),
				rs.getString("role"), rs.getBoolean("suspended"),
				rs.getLong("balance_cents"), rs.getLong("held_cents"));
	}
}
