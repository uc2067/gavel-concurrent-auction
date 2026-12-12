package gavel.server.db;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

import org.springframework.stereotype.Repository;

/**
 * SQL for the {@code bids} table: the history of every accepted bid.
 *
 * <p><b>Idempotent bids.</b> Every bid carries a {@code client_bid_id}, a random id the client
 * makes up once per click (a UUID). If the network drops the answer and the client sends the
 * same bid again, the server sees that (bidder, client_bid_id) already exists and does not
 * apply it twice. The table also has {@code UNIQUE (bidder_id, client_bid_id)}, so even a bug
 * in Java could not store a duplicate. "Idempotent" means doing it twice has the same effect
 * as doing it once, which is exactly what you want for anything involving money.
 */
@Repository
public class BidDao {

	/** Stores an accepted bid. Called inside the same transaction that moved the money. */
	public void insert(Connection c, long auctionId, long bidderId, long amountCents, String clientBidId)
			throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"INSERT INTO bids (auction_id, bidder_id, amount_cents, client_bid_id) VALUES (?, ?, ?, ?)")) {
			ps.setLong(1, auctionId);
			ps.setLong(2, bidderId);
			ps.setLong(3, amountCents);
			ps.setString(4, clientBidId);
			ps.executeUpdate();
		}
	}

	/** True if this bidder already sent a bid with this client id (so this one is a retry). */
	public boolean exists(Connection c, long bidderId, String clientBidId) throws SQLException {
		try (PreparedStatement ps = c.prepareStatement(
				"SELECT 1 FROM bids WHERE bidder_id = ? AND client_bid_id = ?")) {
			ps.setLong(1, bidderId);
			ps.setString(2, clientBidId);
			try (ResultSet rs = ps.executeQuery()) {
				return rs.next();
			}
		}
	}
}
