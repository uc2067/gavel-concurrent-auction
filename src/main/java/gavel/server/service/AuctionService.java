package gavel.server.service;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import gavel.common.AuctionView;
import gavel.common.Money;
import gavel.server.db.AuctionDao;
import gavel.server.db.AuctionRow;
import gavel.server.db.BidDao;
import gavel.server.db.Database;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.server.db.UserRow;

/**
 * The heart of the project: listing, bidding with escrow, closing and settlement.
 *
 * <h2>The concurrency problem</h2>
 * Many users bid on the same auction at the same instant, each on a different server thread
 * (Spring handles each HTTP request on its own thread). Without care, two bids could both read "price $50",
 * both decide they are the new leader, and both take money into escrow. One leader would be
 * wrong and money would be held twice.
 *
 * <h2>The solution: row locks in a fixed order</h2>
 * Every transaction that changes money takes its locks in the same order:
 * <ol>
 *   <li>the auction row ({@code SELECT ... FOR UPDATE}),</li>
 *   <li>then the user rows involved, in ascending id order.</li>
 * </ol>
 * Holding the auction lock means bids on one auction are applied one at a time, and the
 * closer cannot run in the middle of a bid. Because everyone locks in the same order, no two
 * transactions can ever wait for each other in a circle, so deadlocks cannot happen (the tests
 * assert the deadlock-retry counter stays 0). Everything a bid changes (both wallets, the
 * auction, the bid row, the ledger) commits together or not at all.
 *
 * <h2>Escrow</h2>
 * When you become the leader, your bid amount moves from balance to held. When someone
 * outbids you, it moves back. When the auction closes, the winner's held money is paid to the
 * seller. So you can never bid money you do not have, or spend it twice.
 *
 * <p>This class knows nothing about HTTP or JSON. It is called the same way by the REST
 * controllers (through AuctionHouse), the closing scheduler and the tests.
 *
 * <p>It is not annotated with {@code @Service}: two constructor values (anti-snipe seconds and
 * whether to lock) come from settings, so it is built by a {@code @Bean} method in
 * {@code ServerConfig}, which reads them from {@code GavelProperties}.
 */
public class AuctionService {

	private static final Logger log = LoggerFactory.getLogger(AuctionService.class);

	public static final long MIN_DURATION_SECONDS = 10;
	public static final long MAX_DURATION_SECONDS = 7 * 24 * 3600;

	private final Database db;
	private final UserDao users;
	private final AuctionDao auctions;
	private final BidDao bids;
	private final LedgerDao ledger;
	private final long antiSnipeSeconds;

	/** false ONLY for the classroom demo that shows what goes wrong without row locks. */
	private final boolean lockRows;

	/**
	 * Dependencies are passed in (constructor injection) instead of created inside. Tests can
	 * build one with a test database. Nothing is hidden.
	 *
	 * @param antiSnipeSeconds a bid in the last N seconds extends the end to N seconds from now
	 * @param lockRows         true normally; false only for the unsafe demo
	 */
	public AuctionService(Database db, UserDao users, AuctionDao auctions, BidDao bids, LedgerDao ledger,
			long antiSnipeSeconds, boolean lockRows) {
		this.db = db;
		this.users = users;
		this.auctions = auctions;
		this.bids = bids;
		this.ledger = ledger;
		this.antiSnipeSeconds = antiSnipeSeconds;
		this.lockRows = lockRows;
	}

	public boolean isUnsafeMode() {
		return !lockRows;
	}

	/**
	 * Lists a new item for sale and returns the new auction's id.
	 * Input is validated before any database work, so bad requests cost nothing.
	 *
	 * @param reserveCents hidden minimum price, or null for none
	 */
	public long createAuction(long sellerId, String title, long startPriceCents, Long reserveCents,
			long minIncrementCents, long durationSeconds) throws SQLException {
		if (title == null || title.isBlank() || title.length() > 100) {
			throw new ServiceException("Title must be 1-100 characters");
		}
		if (startPriceCents <= 0) {
			throw new ServiceException("Start price must be positive");
		}
		if (reserveCents != null && reserveCents < startPriceCents) {
			throw new ServiceException("Reserve price cannot be below the start price");
		}
		if (minIncrementCents <= 0) {
			throw new ServiceException("Minimum increment must be positive");
		}
		if (durationSeconds < MIN_DURATION_SECONDS || durationSeconds > MAX_DURATION_SECONDS) {
			throw new ServiceException("Duration must be between 10 seconds and 7 days");
		}
		return db.inTransaction(c -> {
			UserRow seller = users.findById(c, sellerId);
			if (seller == null || seller.suspended) {
				throw new ServiceException(ServiceException.Reason.FORBIDDEN, "This account cannot sell");
			}
			return auctions.insert(c, sellerId, title.trim(), startPriceCents, reserveCents,
					minIncrementCents, durationSeconds);
		});
	}

	/**
	 * What a bid changed, so the caller can push live events afterwards.
	 * (A small immutable result object, instead of returning several values some other way.)
	 */
	public static final class BidResult {
		public final long auctionId;
		/** Users whose wallets changed: the bidder and, if outbid, the previous leader. */
		public final List<Long> changedUserIds;
		/** True if this was a retry of a bid that had already been applied (nothing changed). */
		public final boolean duplicate;

		BidResult(long auctionId, List<Long> changedUserIds, boolean duplicate) {
			this.auctionId = auctionId;
			this.changedUserIds = changedUserIds;
			this.duplicate = duplicate;
		}
	}

	/**
	 * Places a bid. This is the most important method in Gavel; every step runs inside ONE
	 * transaction, so either all of it happens or none of it does.
	 *
	 * @param clientBidId a random id chosen by the client for this click; makes retries safe
	 * @throws ServiceException if the bid is refused (too low, not enough money, ended, ...)
	 */
	public BidResult placeBid(long bidderId, long auctionId, long amountCents, String clientBidId)
			throws SQLException {
		if (clientBidId == null || clientBidId.isBlank() || clientBidId.length() > 64) {
			throw new ServiceException("Missing client bid id");
		}
		return db.inTransaction(c -> {
			// STEP 1. Lock the auction row. Concurrent bids on this auction queue up right here,
			// so everything below sees the true current price and cannot be interleaved.
			AuctionRow a = lockRows ? auctions.lockById(c, auctionId) : auctions.findById(c, auctionId);
			if (a == null) {
				throw new ServiceException(ServiceException.Reason.NOT_FOUND, "No such auction");
			}
			// A retry of a bid that already went through: report success, change nothing (idempotency).
			if (bids.exists(c, bidderId, clientBidId)) {
				return new BidResult(auctionId, List.of(), true);
			}
			// Rule checks. They run AFTER the lock, so the values they check cannot change under us.
			if (!a.isOpen() || a.expired) {
				throw new ServiceException("This auction has ended");
			}
			if (a.sellerId == bidderId) {
				throw new ServiceException("You cannot bid on your own auction");
			}
			if (amountCents < a.minimumBidCents()) {
				throw new ServiceException("Bid must be at least " + Money.format(a.minimumBidCents()));
			}

			// STEP 2. Lock the bidder and the previous leader, smallest id first (see UserDao.lockByIds).
			// A TreeSet keeps ids sorted and removes duplicates (when you outbid yourself).
			Long previous = a.currentBidderId;
			TreeSet<Long> ids = new TreeSet<>();
			ids.add(bidderId);
			if (previous != null) {
				ids.add(previous);
			}
			Map<Long, UserRow> locked = lockRows ? users.lockByIds(c, ids) : users.findByIds(c, ids);
			UserRow bidder = locked.get(bidderId);
			if (bidder == null || bidder.suspended) {
				throw new ServiceException(ServiceException.Reason.FORBIDDEN, "This account cannot bid");
			}

			// STEP 3. Move money into escrow.
			if (previous != null && previous == bidderId) {
				// Raising your own leading bid: your old bid is already held, so hold only the difference.
				long extra = amountCents - a.currentPriceCents;
				if (bidder.balanceCents < extra) {
					throw new ServiceException("Not enough money: you need " + Money.format(extra) + " more");
				}
				users.updateMoney(c, bidderId, bidder.balanceCents - extra, bidder.heldCents + extra);
				ledger.insert(c, bidderId, "HOLD", extra, auctionId);
			} else {
				if (bidder.balanceCents < amountCents) {
					throw new ServiceException("Not enough money: your balance is " + Money.format(bidder.balanceCents));
				}
				users.updateMoney(c, bidderId, bidder.balanceCents - amountCents, bidder.heldCents + amountCents);
				ledger.insert(c, bidderId, "HOLD", amountCents, auctionId);
				if (previous != null) {
					// The leader who was just outbid gets their escrow back, in the same transaction.
					UserRow prev = locked.get(previous);
					users.updateMoney(c, previous, prev.balanceCents + a.currentPriceCents,
							prev.heldCents - a.currentPriceCents);
					ledger.insert(c, previous, "RELEASE", a.currentPriceCents, auctionId);
				}
			}

			// STEP 4. Record the new price and leader (applying anti-sniping), then the bid itself.
			if (lockRows) {
				auctions.updateAfterBid(c, auctionId, amountCents, bidderId, antiSnipeSeconds);
			} else {
				auctions.updateAfterBidUnsafe(c, a, amountCents, bidderId);
			}
			bids.insert(c, auctionId, bidderId, amountCents, clientBidId);
			return new BidResult(auctionId, new ArrayList<>(ids), false);
		});
	}

	/** What closing or cancelling changed; null from closeIfExpired if nothing happened. */
	public static final class CloseResult {
		public final long auctionId;
		/** Users whose wallets changed: seller and leader. */
		public final List<Long> changedUserIds;
		/** User id of the winner, or null if not sold. */
		public final Long winnerId;

		CloseResult(long auctionId, List<Long> changedUserIds, Long winnerId) {
			this.auctionId = auctionId;
			this.changedUserIds = changedUserIds;
			this.winnerId = winnerId;
		}
	}

	/**
	 * Closes an auction whose time is up and settles it.
	 *
	 * <p><b>Exactly once:</b> it is safe to call this many times and from many threads at once.
	 * Each call locks the auction row and re-checks that it is still OPEN and expired. The first
	 * caller settles it and marks it CLOSED; every later caller finds it CLOSED and returns null.
	 * The seller is therefore paid exactly once, never twice and never zero times.
	 *
	 * @return what changed, or null if there was nothing to do
	 */
	public CloseResult closeIfExpired(long auctionId) throws SQLException {
		return finish(auctionId, false);
	}

	/** Admin action: ends the auction now, without a sale, and refunds the leader. */
	public CloseResult cancel(long auctionId) throws SQLException {
		CloseResult r = finish(auctionId, true);
		if (r == null) {
			throw new ServiceException("Auction is not open");
		}
		return r;
	}

	/** Shared code for closing (cancel = false) and cancelling (cancel = true). */
	private CloseResult finish(long auctionId, boolean cancel) throws SQLException {
		return db.inTransaction(c -> {
			// Same lock order as a bid: auction first...
			AuctionRow a = auctions.lockById(c, auctionId);
			if (a == null || !a.isOpen()) {
				return null;          // already closed or cancelled by someone else: exactly once
			}
			if (!cancel && !a.expired) {
				return null;          // a late bid extended it (anti-sniping), so it is not over yet
			}
			// ...then users by ascending id.
			TreeSet<Long> ids = new TreeSet<>();
			ids.add(a.sellerId);
			Long leader = a.currentBidderId;
			if (leader != null) {
				ids.add(leader);
			}
			Map<Long, UserRow> locked = users.lockByIds(c, ids);
			Long winner = null;
			if (leader != null) {
				long price = a.currentPriceCents;
				UserRow l = locked.get(leader);
				boolean reserveMet = a.reserveCents == null || price >= a.reserveCents;
				if (!cancel && reserveMet) {
					// Sold: the winner's escrow is paid to the seller.
					UserRow seller = locked.get(a.sellerId);
					users.updateMoney(c, leader, l.balanceCents, l.heldCents - price);
					ledger.insert(c, leader, "PAYMENT", price, auctionId);
					users.updateMoney(c, a.sellerId, seller.balanceCents + price, seller.heldCents);
					ledger.insert(c, a.sellerId, "PAYOUT", price, auctionId);
					winner = leader;
				} else {
					// Not sold (reserve not met, or cancelled): give the escrow back to the leader.
					users.updateMoney(c, leader, l.balanceCents + price, l.heldCents - price);
					ledger.insert(c, leader, "RELEASE", price, auctionId);
				}
			}
			auctions.markFinished(c, auctionId, cancel ? "CANCELLED" : "CLOSED", winner);
			log.debug("Settled auction {}: status {}, winner {}, price {}", auctionId,
					cancel ? "CANCELLED" : "CLOSED", winner, a.currentPriceCents);
			return new CloseResult(auctionId, new ArrayList<>(ids), winner);
		});
	}

	/** Ids of open auctions whose time is up (the scheduler closes these). */
	public List<Long> findExpiredOpenIds() throws SQLException {
		return db.read(auctions::findExpiredOpenIds);
	}

	/** One auction as clients see it, or null if it does not exist. */
	public AuctionView view(long auctionId) throws SQLException {
		return db.read(c -> auctions.view(c, auctionId));
	}

	/** Up to {@code limit} auctions as clients see them: open ones first. */
	public List<AuctionView> list(int limit) throws SQLException {
		return db.read(c -> auctions.listViews(c, limit));
	}
}
