package gavel.common;

/**
 * Everything a client is allowed to see about one auction.
 *
 * <p>This is a DTO (data transfer object): a plain class whose only job is to be turned into
 * JSON and back. The server builds one from the database ({@code AuctionDao.view}) and sends it
 * in three places:
 * <ul>
 *   <li>the answer to GET /api/auctions,</li>
 *   <li>every live AUCTION_EVENT pushed to every connected client,</li>
 *   <li>the answer to creating a listing.</li>
 * </ul>
 *
 * <p>Fields are public and there are no getters, because Jackson (the JSON library Spring uses,
 * and the client too) reads and writes public fields directly; for a pure data carrier that is
 * simpler than a getter per field. Note what is <b>not</b> here: user ids, password hashes, the exact reserve
 * price. A DTO is also a security boundary: only fields you put in it can ever leak.
 *
 * <p><b>Versioning:</b> {@code version} goes up by one every time the auction row changes
 * (a bid, a close). Events can arrive out of order (for example, a list response and an event
 * crossing on the wire), so clients keep only the view with the highest version and ignore
 * anything older. This is a simple form of optimistic concurrency on the client side.
 */
public class AuctionView {

	/** Database id of the auction. */
	public long id;
	/** What is being sold. */
	public String title;
	/** Username of the seller. */
	public String seller;
	/** The first bid must be at least this much. */
	public long startPriceCents;
	/** True if the seller set a hidden minimum price (the reserve). */
	public boolean hasReserve;
	/** True if there is no reserve, or the current price has reached it. The amount itself stays secret. */
	public boolean reserveMet;
	/** Each new bid must beat the current price by at least this much. */
	public long minIncrementCents;
	/** Current highest bid, or null if nobody has bid yet. Long (not long) so it can be null. */
	public Long currentPriceCents;
	/** Username of the current highest bidder, or null. */
	public String leader;
	/** Goes up on every change; clients drop any view older than the one they have. */
	public long version;
	/** OPEN, CLOSED or CANCELLED. */
	public String status;
	/** When the auction ends, in epoch milliseconds measured by the server's clock. */
	public long endsAtMillis;
	/**
	 * The server's clock at the moment this view was made. Clients compare it with their own
	 * clock to work out how far apart the two clocks are, so the countdown shown on screen
	 * is right even if the user's computer clock is a few seconds off.
	 */
	public long serverNowMillis;
	/** Username of the winner once the auction is CLOSED and sold, otherwise null. */
	public String winner;

	/**
	 * The smallest bid the server will accept right now: the start price if there are no bids,
	 * otherwise the current price plus the minimum increment.
	 *
	 * <p>This is a method, not a field, so it is not part of the JSON (Jackson only serializes
	 * methods whose names start with "get" or "is"). The server re-checks the minimum
	 * under a row lock anyway; this is only a convenience for clients.
	 */
	public long minimumBidCents() {
		return currentPriceCents == null ? startPriceCents : currentPriceCents + minIncrementCents;
	}
}
