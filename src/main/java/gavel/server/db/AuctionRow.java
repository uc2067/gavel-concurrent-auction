package gavel.server.db;

/**
 * One row of the {@code auctions} table, as the server sees it (with ids, unlike
 * {@link gavel.common.AuctionView} which is what clients see).
 *
 * <p>All fields are {@code final}: once read, a row object never changes. If the auction
 * changes, the code reads a new row. Immutable objects can be shared between threads
 * without any locking, which removes a whole class of bugs.
 *
 * <p>Nullable numbers use the wrapper type {@code Long} (null = no value in the database);
 * required numbers use the primitive {@code long}.
 */
public final class AuctionRow {
	public final long id;
	public final long sellerId;
	public final String title;
	public final long startPriceCents;
	/** Hidden minimum price, or null if the seller did not set one. */
	public final Long reserveCents;
	public final long minIncrementCents;
	/** Highest bid so far, or null if there are no bids. */
	public final Long currentPriceCents;
	/** User id of the highest bidder, or null. */
	public final Long currentBidderId;
	public final long version;
	/** OPEN, CLOSED or CANCELLED. */
	public final String status;
	public final long endsAtMillis;
	/**
	 * True if the end time has passed, computed by MySQL ({@code ends_at_ms <= now}) in the
	 * same query. Using the database clock means every server thread (and every server, if
	 * there were several) agrees on whether an auction has ended. Two Java threads comparing
	 * against their own {@code System.currentTimeMillis()} could disagree near the deadline.
	 */
	public final boolean expired;
	/** User id of the winner once sold, otherwise null. */
	public final Long winnerId;

	public AuctionRow(long id, long sellerId, String title, long startPriceCents, Long reserveCents,
			long minIncrementCents, Long currentPriceCents, Long currentBidderId, long version,
			String status, long endsAtMillis, boolean expired, Long winnerId) {
		this.id = id;
		this.sellerId = sellerId;
		this.title = title;
		this.startPriceCents = startPriceCents;
		this.reserveCents = reserveCents;
		this.minIncrementCents = minIncrementCents;
		this.currentPriceCents = currentPriceCents;
		this.currentBidderId = currentBidderId;
		this.version = version;
		this.status = status;
		this.endsAtMillis = endsAtMillis;
		this.expired = expired;
		this.winnerId = winnerId;
	}

	/** True while the auction still accepts bids (before any expiry check). */
	public boolean isOpen() {
		return "OPEN".equals(status);
	}

	/** Smallest acceptable next bid: the start price, or the current price plus the increment. */
	public long minimumBidCents() {
		return currentPriceCents == null ? startPriceCents : currentPriceCents + minIncrementCents;
	}
}
