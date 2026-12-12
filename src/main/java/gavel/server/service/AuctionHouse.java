package gavel.server.service;

import java.sql.SQLException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import gavel.common.AuctionView;
import gavel.common.WalletView;
import gavel.server.db.Database;
import gavel.server.db.InvariantChecker;
import gavel.server.db.UserDao;
import gavel.server.db.UserRow;
import gavel.server.events.EventPublisher;

/**
 * The one entry point to Gavel's business logic. Every client action goes through one of its
 * methods, and so does the closing scheduler.
 *
 * <h2>Why this class exists (the Facade pattern)</h2>
 * A facade is one simple entry point in front of a group of classes that would otherwise all
 * need to be called in the right order. It separates two concerns:
 * <ul>
 *   <li><b>the web</b> (HTTP, JSON, tokens): the controllers in {@code gavel.server.web} only
 *       translate a request into one call here and the answer back into JSON;</li>
 *   <li><b>the business</b> (rules, transactions, who gets told what): this class and the
 *       services behind it, which know nothing about HTTP.</li>
 * </ul>
 * Because of this split, the tests drive the whole back end without any web server
 * ({@code AuctionHouseTest}), and a controller method stays two or three lines long.
 *
 * <h2>Pattern of every changing method</h2>
 * <ol>
 *   <li>check who is asking ({@link Account}, admin or not);</li>
 *   <li>call the service, which runs one database transaction and commits;</li>
 *   <li>only after the commit, publish events to every connected client. A client can therefore
 *       never see a price that is later rolled back.</li>
 * </ol>
 *
 * <p>{@code @Service}: Spring creates exactly one AuctionHouse and passes the same instance to
 * every controller, the WebSocket handler and the scheduler. All its fields are final
 * references to thread-safe objects, so many request threads can use it at once.
 */
@Service
public class AuctionHouse {

	private static final Logger log = LoggerFactory.getLogger(AuctionHouse.class);

	/** How many auctions a list request returns at most. */
	private static final int LIST_LIMIT = 200;

	private final Database db;
	private final UserDao users;
	private final AuthService auth;
	private final WalletService wallets;
	private final AuctionService auctions;
	private final EventPublisher events;
	private final InvariantChecker checker;

	/** Constructor injection: Spring passes in the beans; tests pass their own objects. */
	public AuctionHouse(Database db, UserDao users, AuthService auth, WalletService wallets,
			AuctionService auctions, EventPublisher events, InvariantChecker checker) {
		this.db = db;
		this.users = users;
		this.auth = auth;
		this.wallets = wallets;
		this.auctions = auctions;
		this.events = events;
		this.checker = checker;
	}

	// ------------------------------------------------------------------ accounts

	/** Creates a USER account. Anyone may call this (no login needed). */
	public void register(String username, String password) throws SQLException {
		auth.register(username, password);
	}

	/** The result of a successful login: who you are, and your wallet. */
	public record LoginResult(Account account, WalletView wallet) {
	}

	/**
	 * Checks a username and password. The caller (the web layer's TokenStore) remembers the
	 * returned Account for later requests; this class itself is stateless about logins.
	 */
	public LoginResult login(String username, String password) throws SQLException {
		UserRow u = auth.login(username, password);
		return new LoginResult(new Account(u.id, u.username, u.role), WalletService.toView(u));
	}

	// ------------------------------------------------------------------ wallets

	/** The caller's own wallet. */
	public WalletView wallet(Account who) throws SQLException {
		return wallets.wallet(requireLogin(who).id());
	}

	/** Adds play money to the caller's wallet and pushes the new wallet to their open windows. */
	public WalletView deposit(Account who, long amountCents) throws SQLException {
		WalletView w = wallets.deposit(requireLogin(who).id(), amountCents);
		events.walletChanged(w);
		return w;
	}

	// ------------------------------------------------------------------ auctions

	/** Every auction, open ones first. Any logged-in user may list. */
	public List<AuctionView> listAuctions(Account who) throws SQLException {
		requireLogin(who);
		return auctions.list(LIST_LIMIT);
	}

	/** One auction, or a NOT_FOUND refusal. */
	public AuctionView auction(Account who, long auctionId) throws SQLException {
		requireLogin(who);
		AuctionView v = auctions.view(auctionId);
		if (v == null) {
			throw new ServiceException(ServiceException.Reason.NOT_FOUND, "No such auction");
		}
		return v;
	}

	/**
	 * Lists a new item for sale and tells everyone about it.
	 *
	 * @param reserveCents      hidden minimum price, or null
	 * @param minIncrementCents minimum step between bids, or null for the default ($1.00)
	 */
	public AuctionView createAuction(Account who, String title, long startPriceCents, Long reserveCents,
			Long minIncrementCents, long durationSeconds) throws SQLException {
		requireLogin(who);
		long id = auctions.createAuction(who.id(), title, startPriceCents, reserveCents,
				minIncrementCents == null ? 100 : minIncrementCents, durationSeconds);
		AuctionView v = auctions.view(id);
		log.info("User {} listed auction {} '{}'", who.username(), id, v.title);
		events.auctionChanged(v);
		return v;
	}

	/**
	 * Places a bid, then pushes the new price to everyone and the new wallets to the bidder and
	 * the outbid leader.
	 *
	 * @return true if this was a duplicate (a retry of a bid already applied); nothing changed
	 */
	public boolean placeBid(Account who, long auctionId, long amountCents, String clientBidId)
			throws SQLException {
		requireLogin(who);
		AuctionService.BidResult r = auctions.placeBid(who.id(), auctionId, amountCents, clientBidId);
		if (!r.duplicate) {
			log.debug("Bid accepted: {} bid {} on auction {}", who.username(), amountCents, auctionId);
			events.auctionChanged(auctions.view(r.auctionId));
			publishWallets(r.changedUserIds);
		}
		return r.duplicate;
	}

	/**
	 * Closes every auction whose time is up and tells everyone. Called twice a second by
	 * {@code AuctionCloser}. Safe to call from several threads: each close re-checks under the
	 * auction's row lock, so an auction is settled exactly once.
	 *
	 * @return how many auctions this call closed
	 */
	public int closeExpiredAuctions() throws SQLException {
		int closed = 0;
		for (long id : auctions.findExpiredOpenIds()) {
			AuctionService.CloseResult r = auctions.closeIfExpired(id);
			if (r != null) {
				closed++;
				log.info("Auction {} closed: {}", id, r.winnerId == null ? "not sold" : "sold to user " + r.winnerId);
				events.auctionChanged(auctions.view(r.auctionId));
				publishWallets(r.changedUserIds);
			}
		}
		return closed;
	}

	/** Admin only: ends an auction now without a sale and refunds the leader. */
	public void cancelAuction(Account who, long auctionId) throws SQLException {
		requireAdmin(who);
		AuctionService.CloseResult r = auctions.cancel(auctionId);
		log.info("Admin {} cancelled auction {}", who.username(), auctionId);
		events.auctionChanged(auctions.view(r.auctionId));
		publishWallets(r.changedUserIds);
	}

	/** Admin only: suspends or un-suspends a user (they can no longer log in, bid or sell). */
	public void setSuspended(Account who, String username, boolean suspended) throws SQLException {
		requireAdmin(who);
		boolean found = db.inTransaction(c -> users.setSuspended(c, username, suspended));
		if (!found) {
			throw new ServiceException(ServiceException.Reason.NOT_FOUND, "No such user: " + username);
		}
		log.info("Admin {} set suspended={} for {}", who.username(), suspended, username);
	}

	/** Admin only: runs every correctness rule against the live database (empty list = all hold). */
	public List<String> checkInvariants(Account who) throws SQLException {
		requireAdmin(who);
		return checker.check(db);
	}

	// ------------------------------------------------------------------ plumbing

	/** The live-event publisher; the WebSocket handler registers each connected window here. */
	public EventPublisher events() {
		return events;
	}

	/** True when the server runs WITHOUT row locks (classroom demo only). */
	public boolean isUnsafe() {
		return auctions.isUnsafeMode();
	}

	/** Sends a fresh wallet to the open windows of each user whose money changed. */
	private void publishWallets(List<Long> userIds) throws SQLException {
		for (long id : userIds) {
			events.walletChanged(wallets.wallet(id));
		}
	}

	private static Account requireLogin(Account who) {
		if (who == null) {
			throw new ServiceException(ServiceException.Reason.UNAUTHENTICATED, "Please log in first");
		}
		return who;
	}

	private static void requireAdmin(Account who) {
		if (!requireLogin(who).isAdmin()) {
			throw new ServiceException(ServiceException.Reason.FORBIDDEN, "Admins only");
		}
	}
}
