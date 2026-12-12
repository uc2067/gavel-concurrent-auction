package gavel.server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import org.springframework.stereotype.Repository;

/**
 * Writes to the {@code ledger} table: an append-only history of every money movement.
 *
 * <p>Wallet balances in the {@code users} table are the "current state"; the ledger is the
 * "story of how we got here". Keeping both lets {@link InvariantChecker} prove they agree:
 * replaying a user's ledger lines must give exactly their current balance and held amount.
 * Banks keep books the same way (double-entry bookkeeping); a mismatch means a bug.
 *
 * <p>Kinds: DEPOSIT (balance +), HOLD (balance -, held +), RELEASE (held -, balance +),
 * PAYMENT (winner's held -), PAYOUT (seller's balance +). See schema.sql.
 *
 * <p><b>DAO pattern:</b> a DAO (data access object) contains only SQL for one table. It
 * never opens connections or transactions itself; it receives the {@link Connection} of the
 * caller's transaction. That way one service method can call several DAOs and have all of
 * their SQL commit or roll back together.
 */
@Repository
public class LedgerDao {

	/**
	 * Appends one money movement. Uses a PreparedStatement with ? placeholders, never string
	 * concatenation of values, so user input can never change the SQL (no SQL injection).
	 *
	 * @param auctionId the auction this movement belongs to, or null for a deposit
	 */
	public void insert(Connection c, long userId, String kind, long amountCents, Long auctionId)
			throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"INSERT INTO ledger (user_id, kind, amount_cents, auction_id) VALUES (?, ?, ?, ?)")) {
			ps.setLong(1, userId);
			ps.setString(2, kind);
			ps.setLong(3, amountCents);
			ps.setObject(4, auctionId);   // setObject writes SQL NULL when auctionId is null
			ps.executeUpdate();
		}
	}
}
