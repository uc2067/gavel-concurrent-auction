package gavel.server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Component;

/**
 * Proves, with SQL, that the data is correct. This is how Gavel shows its central claim
 * ("correct under concurrency") instead of just asserting it.
 *
 * <p>An <b>invariant</b> is a rule that must be true at every moment, no matter how many
 * bids happen at once. Gavel's rules:
 * <ol>
 *   <li><b>Money is conserved:</b> all money in all wallets (balance + held) equals all money
 *       ever deposited. Bidding moves money around; it never creates or destroys it.</li>
 *   <li><b>Each wallet matches its ledger:</b> replaying a user's ledger lines gives exactly
 *       their stored balance and held amount.</li>
 *   <li><b>Escrow matches bids:</b> a user's held money equals the current prices of the open
 *       auctions they are leading. Nothing is held for an auction they lost.</li>
 *   <li><b>Bids rise properly and the auction shows its last bid:</b> each accepted bid beats
 *       the previous one by at least the minimum step, and the auction's price and leader are
 *       those of its last accepted bid (so there is exactly one leader).</li>
 *   <li><b>Exactly-once settlement:</b> a sold auction has exactly one PAYMENT and one PAYOUT
 *       of the final price; every other auction has none.</li>
 * </ol>
 *
 * <p><b>How each check works:</b> every query selects the rows that <i>break</i> a rule. A
 * healthy database returns no rows, so {@link #check} returns an empty list. On a broken
 * database it returns readable messages, at most 5 per rule.
 *
 * <p>Used by the JUnit tests (after hammering the server with threads), by the bot load test,
 * by the {@code CheckInvariants} tool, and by the admin's "Check correctness" menu item in the
 * app (GET /api/admin/invariants). The unsafe demo mode makes these checks fail,
 * which shows the locks are what keeps them passing.
 */
@Component
public class InvariantChecker {

	/** Runs every check using a connection from the pool. */
	public List<String> check(Database db) throws SQLException {
		return db.read(this::check);
	}

	/** Runs every check on the given connection. Returns an empty list if all rules hold. */
	public List<String> check(Connection c) throws SQLException {
		List<String> problems = new ArrayList<>();

		// 1. Money is conserved: all money in the system came from deposits.
		violations(c, problems, "Money conserved",
				"SELECT CONCAT('total ', t.total, ' but deposits ', d.deposits) FROM "
				+ "(SELECT COALESCE(SUM(balance_cents + held_cents), 0) AS total FROM users) t, "
				+ "(SELECT COALESCE(SUM(amount_cents), 0) AS deposits FROM ledger WHERE kind = 'DEPOSIT') d "
				+ "WHERE t.total <> d.deposits");

		// 2. Every wallet matches its own ledger history.
		violations(c, problems, "Wallet matches ledger",
				"SELECT CONCAT(u.username, ': balance ', u.balance_cents, ' held ', u.held_cents, "
				+ "' but ledger says ', COALESCE(l.bal, 0), ' / ', COALESCE(l.held, 0)) "
				+ "FROM users u LEFT JOIN ("
				+ "  SELECT user_id,"
				+ "   SUM(CASE kind WHEN 'DEPOSIT' THEN amount_cents WHEN 'HOLD' THEN -amount_cents"
				+ "       WHEN 'RELEASE' THEN amount_cents WHEN 'PAYOUT' THEN amount_cents ELSE 0 END) AS bal,"
				+ "   SUM(CASE kind WHEN 'HOLD' THEN amount_cents WHEN 'RELEASE' THEN -amount_cents"
				+ "       WHEN 'PAYMENT' THEN -amount_cents ELSE 0 END) AS held"
				+ "  FROM ledger GROUP BY user_id) l ON l.user_id = u.id "
				+ "WHERE u.balance_cents <> COALESCE(l.bal, 0) OR u.held_cents <> COALESCE(l.held, 0)");

		// 3. Escrow matches bids: held money equals the prices of open auctions the user leads.
		violations(c, problems, "Escrow matches bids",
				"SELECT CONCAT(u.username, ': held ', u.held_cents, ' but leads ', COALESCE(x.leading_cents, 0)) "
				+ "FROM users u LEFT JOIN ("
				+ "  SELECT current_bidder_id AS uid, SUM(current_price_cents) AS leading_cents FROM auctions"
				+ "  WHERE status = 'OPEN' AND current_bidder_id IS NOT NULL GROUP BY current_bidder_id) x"
				+ " ON x.uid = u.id WHERE u.held_cents <> COALESCE(x.leading_cents, 0)");

		// 4. One leader per auction: accepted bids rise by at least the minimum step,
		//    and the auction's price and leader are those of its last accepted bid.
		//    LAG(...) OVER (...) is a window function: "the previous bid's amount on the same auction".
		violations(c, problems, "Bids rise by the minimum step",
				"SELECT CONCAT('auction ', b.auction_id, ' bid ', b.id, ' of ', b.amount_cents, "
				+ "' after ', COALESCE(b.prev, 'none')) "
				+ "FROM (SELECT id, auction_id, amount_cents,"
				+ "        LAG(amount_cents) OVER (PARTITION BY auction_id ORDER BY id) AS prev FROM bids) b "
				+ "JOIN auctions a ON a.id = b.auction_id "
				+ "WHERE (b.prev IS NULL AND b.amount_cents < a.start_price_cents) "
				+ "   OR (b.prev IS NOT NULL AND b.amount_cents < b.prev + a.min_increment_cents)");
		//    ROW_NUMBER() = 1 picks each auction's newest bid. "<=>" is MySQL's NULL-safe equals,
		//    so "NOT (x <=> y)" means "x and y differ, counting NULL as a value".
		violations(c, problems, "Auction shows its last bid",
				"SELECT CONCAT('auction ', a.id, ' shows ', COALESCE(a.current_price_cents, 'none'), "
				+ "' by user ', COALESCE(a.current_bidder_id, 'none'), "
				+ "' but last bid is ', COALESCE(lb.amount_cents, 'none'), ' by user ', COALESCE(lb.bidder_id, 'none')) "
				+ "FROM auctions a LEFT JOIN ("
				+ "  SELECT auction_id, amount_cents, bidder_id FROM ("
				+ "    SELECT auction_id, amount_cents, bidder_id,"
				+ "           ROW_NUMBER() OVER (PARTITION BY auction_id ORDER BY id DESC) AS rn FROM bids) r"
				+ "  WHERE r.rn = 1) lb ON lb.auction_id = a.id "
				+ "WHERE NOT (a.current_price_cents <=> lb.amount_cents) "
				+ "   OR NOT (a.current_bidder_id <=> lb.bidder_id)");

		// 5. Exactly-once closing: a sold auction has one payment and one payout of the final price;
		//    unsold, cancelled and open auctions have none.
		violations(c, problems, "Exactly-once settlement",
				"SELECT CONCAT('auction ', a.id, ' (', a.status, ') has ', COALESCE(p.n, 0), ' payments and ', "
				+ "COALESCE(o.n, 0), ' payouts') "
				+ "FROM auctions a "
				+ "LEFT JOIN (SELECT auction_id, COUNT(*) n, SUM(amount_cents) s FROM ledger WHERE kind = 'PAYMENT' GROUP BY auction_id) p ON p.auction_id = a.id "
				+ "LEFT JOIN (SELECT auction_id, COUNT(*) n, SUM(amount_cents) s FROM ledger WHERE kind = 'PAYOUT' GROUP BY auction_id) o ON o.auction_id = a.id "
				+ "WHERE CASE WHEN a.winner_id IS NOT NULL "
				+ "  THEN NOT (COALESCE(p.n, 0) = 1 AND COALESCE(o.n, 0) = 1 AND p.s = a.current_price_cents AND o.s = a.current_price_cents) "
				+ "  ELSE COALESCE(p.n, 0) + COALESCE(o.n, 0) > 0 END");

		return problems;
	}

	/**
	 * Runs one rule's query. Every row it returns is one violation; the query's first column is
	 * the human-readable description. Only the first 5 are listed so a badly broken database
	 * does not flood the log.
	 */
	private void violations(Connection c, List<String> out, String rule, String sql) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
			int shown = 0;
			while (rs.next()) {
				if (shown++ < 5) {
					out.add(rule + " BROKEN: " + rs.getString(1));
				}
			}
			if (shown > 5) {
				out.add(rule + " BROKEN: ... and " + (shown - 5) + " more");
			}
		}
	}
}
