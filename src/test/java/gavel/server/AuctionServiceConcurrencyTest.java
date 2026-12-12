package gavel.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import gavel.common.AuctionView;
import gavel.server.db.AuctionDao;
import gavel.server.db.BidDao;
import gavel.server.db.Database;
import gavel.server.db.InvariantChecker;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.server.db.UserRow;
import gavel.server.service.AuctionService;
import gavel.server.service.AuthService;
import gavel.server.service.PasswordHasher;
import gavel.server.service.ServiceException;
import gavel.server.service.WalletService;
import gavel.support.TestDatabase;

// Concurrency tests against a real MySQL database (gavel.test.db-url in application.properties).
// Each test starts many threads at the same instant with a CountDownLatch, then checks that
// every correctness rule still holds and that no deadlock ever had to be retried.
// If the test database is not reachable, the tests are skipped rather than failing.
@Tag("database")
@DisplayName("AuctionService under concurrent load")
class AuctionServiceConcurrencyTest {

	private static Database db;
	private static AuctionService auctions;
	private static WalletService wallets;
	private static AuthService auth;
	private static final UserDao USERS = new UserDao();
	private static final AuctionDao AUCTIONS = new AuctionDao();

	@BeforeAll
	static void connect() {
		db = TestDatabase.open(30);
		PasswordHasher hasher = new PasswordHasher("test-pepper", 4);   // low cost: tests stay fast
		auth = new AuthService(db, USERS, hasher);
		wallets = new WalletService(db, USERS, new LedgerDao());
		auctions = new AuctionService(db, USERS, AUCTIONS, new BidDao(), new LedgerDao(), 30, true);
	}

	@AfterAll
	static void disconnect() {
		if (db != null) {
			db.close();
		}
	}

	@BeforeEach
	void cleanDatabase() throws SQLException {
		db.resetSchema();
	}

	@Test
	@DisplayName("25 bidders at the same instant: one leader per step, money conserved, no deadlocks")
	void manyBiddersAtTheSameInstant_oneLeaderAndMoneyConserved() throws Exception {
		long seller = user("seller", 0);
		long auction = auctions.createAuction(seller, "Painting", 100, null, 100, 600);
		int bidders = 25;
		List<Long> ids = new ArrayList<>();
		for (int i = 0; i < bidders; i++) {
			ids.add(user("bidder" + i, 1_000_00));
		}
		AtomicInteger accepted = new AtomicInteger();
		long retriesBefore = db.retryCount();

		// Every bidder tries 20 bids, all starting at the same moment.
		runAtSameInstant(bidders, i -> () -> {
			for (int k = 0; k < 20; k++) {
				AuctionView v = auctions.view(auction);
				try {
					auctions.placeBid(ids.get(i), auction, v.minimumBidCents(), UUID.randomUUID().toString());
					accepted.incrementAndGet();
				} catch (ServiceException outbid) {
					// someone else got that price first: expected under contention
				}
			}
			return null;
		});

		assertTrue(accepted.get() > 0);
		assertNoViolations();
		assertEquals(retriesBefore, db.retryCount(), "a deadlock happened and had to be retried");
		AuctionView v = auctions.view(auction);
		assertEquals(100 + 100L * (accepted.get() - 1), v.currentPriceCents,
				"each accepted bid should be exactly one step above the previous one");
	}

	@Test
	@DisplayName("10 threads closing one auction settle it exactly once")
	void concurrentClosersSettleExactlyOnce() throws Exception {
		long seller = user("seller", 0);
		long buyer = user("buyer", 500_00);
		long auction = auctions.createAuction(seller, "Lamp", 1000, null, 100, 600);
		auctions.placeBid(buyer, auction, 2500, "bid-1");
		db.inTransaction(c -> {
			AUCTIONS.expireNow(c, auction);
			return null;
		});

		AtomicInteger closedBy = new AtomicInteger();
		runAtSameInstant(10, i -> () -> {
			if (auctions.closeIfExpired(auction) != null) {
				closedBy.incrementAndGet();
			}
			return null;
		});

		assertEquals(1, closedBy.get(), "exactly one thread should close the auction");
		assertNoViolations();
		assertEquals(500_00 - 2500, wallet(buyer).balanceCents);
		assertEquals(0, wallet(buyer).heldCents);
		assertEquals(2500, wallet(seller).balanceCents);
		assertEquals("CLOSED", auctions.view(auction).status);
	}

	@Test
	@DisplayName("a bid retried 8 times with the same id is applied once")
	void retriedBidWithSameIdIsAppliedOnce() throws Exception {
		long seller = user("seller", 0);
		long buyer = user("buyer", 100_00);
		long auction = auctions.createAuction(seller, "Book", 500, null, 100, 600);

		runAtSameInstant(8, i -> () -> auctions.placeBid(buyer, auction, 700, "same-id"));

		assertEquals(100_00 - 700, wallet(buyer).balanceCents);
		assertEquals(700, wallet(buyer).heldCents);
		assertNoViolations();
	}

	@Test
	@DisplayName("500 concurrent deposits add up to the exact total")
	void concurrentDepositsAddUpExactly() throws Exception {
		long u = user("saver", 0);
		runAtSameInstant(20, i -> () -> {
			for (int k = 0; k < 25; k++) {
				wallets.deposit(u, 1_00);
			}
			return null;
		});
		assertEquals(20 * 25 * 1_00, wallet(u).balanceCents);
		assertNoViolations();
	}

	@Test
	@DisplayName("cross-bidding on two auctions never deadlocks")
	void crossBiddingOnTwoAuctionsNeverDeadlocks() throws Exception {
		long seller = user("seller", 0);
		long a = user("alice", 10_000_00);
		long b = user("bob", 10_000_00);
		long auction1 = auctions.createAuction(seller, "One", 100, null, 100, 600);
		long auction2 = auctions.createAuction(seller, "Two", 100, null, 100, 600);
		long retriesBefore = db.retryCount();

		// Alice and Bob keep outbidding each other on both auctions, so every bid locks
		// both of their rows. A wrong lock order would deadlock here.
		long[] bidders = { a, b, a, b };
		long[] targets = { auction1, auction1, auction2, auction2 };
		runAtSameInstant(4, i -> () -> {
			for (int k = 0; k < 40; k++) {
				try {
					long min = auctions.view(targets[i]).minimumBidCents();
					auctions.placeBid(bidders[i], targets[i], min, UUID.randomUUID().toString());
				} catch (ServiceException ignored) {
					// outbid or already leading at that price
				}
			}
			return null;
		});

		assertEquals(retriesBefore, db.retryCount(), "a deadlock happened and had to be retried");
		assertNoViolations();
	}

	@Test
	@DisplayName("business rules: own auction, funds, minimum step, reserve refund")
	void businessRulesAreEnforced() throws Exception {
		long seller = user("seller", 0);
		long poor = user("poor", 5_00);
		long rich = user("rich", 1_000_00);
		long auction = auctions.createAuction(seller, "Watch", 1000, 5000L, 100, 600);

		assertThrows(ServiceException.class, () -> auctions.placeBid(seller, auction, 2000, "x1"),
				"seller cannot bid on own auction");
		assertThrows(ServiceException.class, () -> auctions.placeBid(poor, auction, 1000, "x2"),
				"not enough money");
		assertThrows(ServiceException.class, () -> auctions.placeBid(rich, auction, 999, "x3"),
				"below start price");
		auctions.placeBid(rich, auction, 1000, "x4");
		assertThrows(ServiceException.class, () -> auctions.placeBid(rich, auction, 1050, "x5"),
				"below minimum step");
		auctions.placeBid(rich, auction, 1200, "x6");   // raising own bid holds only the difference
		assertEquals(1200, wallet(rich).heldCents);

		// Reserve not met: at close the leader is refunded and nothing is sold.
		db.inTransaction(c -> {
			AUCTIONS.expireNow(c, auction);
			return null;
		});
		AuctionService.CloseResult r = auctions.closeIfExpired(auction);
		assertNotNull(r);
		assertNull(r.winnerId);
		assertEquals(1_000_00, wallet(rich).balanceCents);
		assertEquals(0, wallet(seller).balanceCents);
		assertThrows(ServiceException.class, () -> auctions.placeBid(rich, auction, 5000, "x7"),
				"closed auction");
		assertNoViolations();
	}

	@Test
	@DisplayName("a bid in the last 30 seconds extends the auction (anti-sniping)")
	void lateBidExtendsTheAuction() throws Exception {
		long seller = user("seller", 0);
		long buyer = user("buyer", 100_00);
		long auction = auctions.createAuction(seller, "Clock", 100, null, 100, 10);   // ends in 10s
		auctions.placeBid(buyer, auction, 100, "late");
		AuctionView v = auctions.view(auction);
		long secondsLeft = (v.endsAtMillis - v.serverNowMillis) / 1000;
		assertTrue(secondsLeft >= 28, "a bid in the last 30s should extend the end, but " + secondsLeft + "s left");
		assertNull(auctions.closeIfExpired(auction), "should not close before its (extended) end");
	}

	// ---------- helpers ----------

	private interface Task {
		Object call() throws Exception;
	}

	private interface TaskFactory {
		Task make(int threadIndex);
	}

	// Starts n threads that all wait on one latch, releases them together, and rethrows failures.
	private static void runAtSameInstant(int n, TaskFactory factory) throws Exception {
		ExecutorService pool = Executors.newFixedThreadPool(n);
		CountDownLatch ready = new CountDownLatch(n);
		CountDownLatch go = new CountDownLatch(1);
		List<Future<Object>> futures = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			Task t = factory.make(i);
			Callable<Object> c = () -> {
				ready.countDown();
				go.await();
				return t.call();
			};
			futures.add(pool.submit(c));
		}
		ready.await();
		go.countDown();
		for (Future<Object> f : futures) {
			f.get(60, TimeUnit.SECONDS);
		}
		pool.shutdown();
	}

	private static long user(String name, long depositCents) throws SQLException {
		long id = auth.register(name, "password1");
		if (depositCents > 0) {
			wallets.deposit(id, depositCents);
		}
		return id;
	}

	private static UserRow wallet(long id) throws SQLException {
		return db.read(c -> USERS.findById(c, id));
	}

	private static void assertNoViolations() throws SQLException {
		List<String> problems = new InvariantChecker().check(db);
		assertTrue(problems.isEmpty(), "Correctness rules broken: " + problems);
	}
}
