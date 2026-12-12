package gavel.server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;

import org.springframework.stereotype.Repository;

import gavel.common.AuctionView;

/**
 * SQL for the {@code auctions} table.
 *
 * <p>Two kinds of reads live here:
 * <ul>
 *   <li>{@link AuctionRow} reads (with ids) for the server's own logic, optionally with a
 *       {@code FOR UPDATE} row lock;</li>
 *   <li>{@link AuctionView} reads (with usernames, no ids) for clients, built with JOINs to the
 *       users table.</li>
 * </ul>
 *
 * <p><b>One clock.</b> Every time-based decision ("has it ended?", "extend by 30 s") uses the
 * MySQL server's clock ({@link #NOW_MS}), never the Java clock. With many threads involved, one
 * shared clock avoids arguments about who is right. Times are stored as epoch milliseconds, so
 * time zones never play a part.
 */
@Repository
public class AuctionDao {

	/**
	 * SQL expression for "now" in epoch milliseconds, from the database clock.
	 * {@code NOW(3)} is the current time with milliseconds; {@code UNIX_TIMESTAMP} turns it into
	 * seconds since 1970 (time-zone independent); * 1000 gives milliseconds.
	 */
	public static final String NOW_MS = "CAST(UNIX_TIMESTAMP(NOW(3)) * 1000 AS SIGNED)";

	/** Columns for an AuctionRow; {@code expired} is computed by MySQL from its own clock. */
	private static final String COLUMNS =
			"id, seller_id, title, start_price_cents, reserve_cents, min_increment_cents, "
			+ "current_price_cents, current_bidder_id, version, status, winner_id, ends_at_ms, "
			+ "(ends_at_ms <= " + NOW_MS + ") AS expired";

	/** Creates a listing that ends {@code durationSeconds} from now (database time) and returns its id. */
	public long insert(Connection c, long sellerId, String title, long startPriceCents, Long reserveCents,
			long minIncrementCents, long durationSeconds) throws SQLException {
		String sql = "INSERT INTO auctions (seller_id, title, start_price_cents, reserve_cents, "
				+ "min_increment_cents, ends_at_ms) VALUES (?, ?, ?, ?, ?, " + NOW_MS + " + ? * 1000)";
		try (PreparedStatement ps = c.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
			ps.setLong(1, sellerId);
			ps.setString(2, title);
			ps.setLong(3, startPriceCents);
			ps.setObject(4, reserveCents);   // setObject writes SQL NULL when reserveCents is null
			ps.setLong(5, minIncrementCents);
			ps.setLong(6, durationSeconds);
			ps.executeUpdate();
			try (ResultSet keys = ps.getGeneratedKeys()) {
				keys.next();
				return keys.getLong(1);
			}
		}
	}

	/**
	 * Reads an auction and <b>locks its row</b> until the transaction ends.
	 *
	 * <p>This is the first lock every bid and every close takes. While one transaction holds it,
	 * every other bid on the same auction (and the closer) waits here, so bids on one auction are
	 * applied strictly one after another. Bids on <i>different</i> auctions lock different rows and
	 * still run in parallel, so the system stays fast.
	 */
	public AuctionRow lockById(Connection c, long id) throws SQLException {
		return one(c, "SELECT " + COLUMNS + " FROM auctions WHERE id = ? FOR UPDATE", id);
	}

	/** Same row without a lock. Only the deliberately unsafe demo mode uses this for bids. */
	public AuctionRow findById(Connection c, long id) throws SQLException {
		return one(c, "SELECT " + COLUMNS + " FROM auctions WHERE id = ?", id);
	}

	/**
	 * Records a new leading bid and applies the <b>anti-sniping</b> rule in the same statement.
	 *
	 * <p>"Sniping" is bidding in the last second so nobody can answer. The rule:
	 * {@code ends_at_ms = GREATEST(ends_at_ms, now + antiSnipeSeconds)}. If more than
	 * antiSnipeSeconds remain, GREATEST keeps the old end; if fewer remain, the end moves to
	 * antiSnipeSeconds from now, giving everyone time to respond.
	 *
	 * <p>{@code version = version + 1} is computed by the database from the locked row, so it can
	 * never go backwards.
	 */
	public void updateAfterBid(Connection c, long id, long priceCents, long bidderId, long antiSnipeSeconds)
			throws SQLException {
		String sql = "UPDATE auctions SET current_price_cents = ?, current_bidder_id = ?, version = version + 1, "
				+ "ends_at_ms = GREATEST(ends_at_ms, " + NOW_MS + " + ? * 1000) WHERE id = ?";
		try (PreparedStatement ps = c.prepareStatement(sql)) {
			ps.setLong(1, priceCents);
			ps.setLong(2, bidderId);
			ps.setLong(3, antiSnipeSeconds);
			ps.setLong(4, id);
			ps.executeUpdate();
		}
	}

	/**
	 * Unsafe demo mode only: writes absolute values computed from an <b>unlocked</b> read.
	 * Two bids that read the same old row both "win" and the second silently overwrites the
	 * first (a lost update). The invariant checker then reports broken rules. This exists only
	 * to demonstrate why the locks above are necessary.
	 */
	public void updateAfterBidUnsafe(Connection c, AuctionRow seen, long priceCents, long bidderId)
			throws SQLException {
		String sql = "UPDATE auctions SET current_price_cents = ?, current_bidder_id = ?, version = ? WHERE id = ?";
		try (PreparedStatement ps = c.prepareStatement(sql)) {
			ps.setLong(1, priceCents);
			ps.setLong(2, bidderId);
			ps.setLong(3, seen.version + 1);
			ps.setLong(4, seen.id);
			ps.executeUpdate();
		}
	}

	/** Marks an auction CLOSED or CANCELLED and records the winner (null if not sold). */
	public void markFinished(Connection c, long id, String status, Long winnerId) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"UPDATE auctions SET status = ?, winner_id = ?, version = version + 1 WHERE id = ?")) {
			ps.setString(1, status);
			ps.setObject(2, winnerId);
			ps.setLong(3, id);
			ps.executeUpdate();
		}
	}

	/**
	 * Ids of OPEN auctions whose end time has passed. The closer calls this twice a second;
	 * the index {@code auctions_status_ends (status, ends_at_ms)} in schema.sql makes it fast.
	 */
	public List<Long> findExpiredOpenIds(Connection c) throws SQLException {
		List<Long> ids = new ArrayList<>();
		try (PreparedStatement ps = c.prepareStatement(
				"SELECT id FROM auctions WHERE status = 'OPEN' AND ends_at_ms <= " + NOW_MS + " ORDER BY ends_at_ms");
				ResultSet rs = ps.executeQuery()) {
			while (rs.next()) {
				ids.add(rs.getLong(1));
			}
		}
		return ids;
	}

	/** Moves an auction's end one second into the past. Tests use this to simulate time running out. */
	public void expireNow(Connection c, long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"UPDATE auctions SET ends_at_ms = " + NOW_MS + " - 1000 WHERE id = ?")) {
			ps.setLong(1, id);
			ps.executeUpdate();
		}
	}

	/**
	 * The client-facing view. JOINs replace user ids with usernames: {@code s} is the seller,
	 * {@code b} the current bidder and {@code w} the winner. LEFT JOIN keeps the auction even
	 * when there is no bidder or winner yet (those columns are then NULL).
	 */
	private static final String VIEW_SQL =
			"SELECT a.id, a.title, s.username AS seller, a.start_price_cents, a.reserve_cents, "
			+ "a.min_increment_cents, a.current_price_cents, b.username AS leader, a.version, a.status, "
			+ "a.ends_at_ms AS ends_ms, " + NOW_MS + " AS now_ms, w.username AS winner "
			+ "FROM auctions a JOIN users s ON s.id = a.seller_id "
			+ "LEFT JOIN users b ON b.id = a.current_bidder_id "
			+ "LEFT JOIN users w ON w.id = a.winner_id ";

	/** One auction as clients see it, or null if there is no such id. */
	public AuctionView view(Connection c, long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(VIEW_SQL + "WHERE a.id = ?")) {
			ps.setLong(1, id);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next() ? mapView(rs) : null;
			}
		}
	}

	/** Open auctions first (ending soonest first), then the most recently finished ones. */
	public List<AuctionView> listViews(Connection c, int limit) throws SQLException {
		String sql = VIEW_SQL + "ORDER BY (a.status = 'OPEN') DESC, "
				+ "CASE WHEN a.status = 'OPEN' THEN a.ends_at_ms END ASC, a.ends_at_ms DESC LIMIT ?";
		List<AuctionView> list = new ArrayList<>();
		try (PreparedStatement ps = c.prepareStatement(sql)) {
			ps.setInt(1, limit);
			try (ResultSet rs = ps.executeQuery()) {
				while (rs.next()) {
					list.add(mapView(rs));
				}
			}
		}
		return list;
	}

	/**
	 * Builds an AuctionView from the current row. Note {@code rs.wasNull()}: JDBC's getLong
	 * returns 0 for SQL NULL, so you must ask right after reading whether it was really NULL.
	 * The exact reserve price is used only to compute {@code reserveMet}; it is never sent.
	 */
	private AuctionView mapView(ResultSet rs) throws SQLException {
		AuctionView v = new AuctionView();
		v.id = rs.getLong("id");
		v.title = rs.getString("title");
		v.seller = rs.getString("seller");
		v.startPriceCents = rs.getLong("start_price_cents");
		long reserve = rs.getLong("reserve_cents");
		v.hasReserve = !rs.wasNull();
		v.minIncrementCents = rs.getLong("min_increment_cents");
		long price = rs.getLong("current_price_cents");
		v.currentPriceCents = rs.wasNull() ? null : price;
		v.reserveMet = !v.hasReserve || (v.currentPriceCents != null && v.currentPriceCents >= reserve);
		v.leader = rs.getString("leader");
		v.version = rs.getLong("version");
		v.status = rs.getString("status");
		v.endsAtMillis = rs.getLong("ends_ms");
		v.serverNowMillis = rs.getLong("now_ms");
		v.winner = rs.getString("winner");
		return v;
	}

	/** Runs a single-row AuctionRow query, returning null if there is no such row. */
	private AuctionRow one(Connection c, String sql, long id) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(sql)) {
			ps.setLong(1, id);
			try (ResultSet rs = ps.executeQuery()) {
				if (!rs.next()) {
					return null;
				}
				return new AuctionRow(rs.getLong("id"), rs.getLong("seller_id"), rs.getString("title"),
						rs.getLong("start_price_cents"), nullableLong(rs, "reserve_cents"),
						rs.getLong("min_increment_cents"), nullableLong(rs, "current_price_cents"),
						nullableLong(rs, "current_bidder_id"), rs.getLong("version"), rs.getString("status"),
						rs.getLong("ends_at_ms"), rs.getBoolean("expired"), nullableLong(rs, "winner_id"));
			}
		}
	}

	/** Reads a nullable BIGINT column as a Long (null for SQL NULL). */
	private static Long nullableLong(ResultSet rs, String col) throws SQLException {
		long v = rs.getLong(col);
		return rs.wasNull() ? null : v;
	}
}
