package gavel.tools;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import gavel.client.GavelApi;
import gavel.common.AuctionView;
import gavel.common.api.ApiTypes.NewAuctionRequest;
import gavel.server.db.Database;
import gavel.server.db.InvariantChecker;

/**
 * Load test and live demo: many bot clients bid against each other at the same time, each over
 * its own HTTP connection with its own live WebSocket, exactly like real app windows. Then
 * {@link InvariantChecker} verifies every correctness rule in the database.
 *
 * <p><b>How to use it in the demo:</b> start GavelServerApplication, then run this class. It
 * prints PASS. Then restart the server with the program argument {@code --gavel.unsafe=true}
 * (row locks switched off) and run it again: it prints FAIL with a list of broken rules (lost
 * updates, money created from nothing). Same code, same load, only the locks differ. That is
 * the project's main evidence.
 *
 * <p>Arguments (all optional): {@code bots seconds auctions}, default 30 bots, 20 s, 3 auctions.
 *
 * <p>Concurrency tools used here:
 * <ul>
 *   <li>a {@link CountDownLatch} "starting gun": every bot thread waits on it, then all start
 *       at the same instant, which maximises contention;</li>
 *   <li>{@link AtomicInteger} counters that many threads increment safely;</li>
 *   <li>a {@link ConcurrentHashMap} of the newest auction views, updated by pushed events and
 *       merged by version so an older event never replaces a newer one.</li>
 * </ul>
 */
public final class BotLoadTest {

	private static final Logger log = LoggerFactory.getLogger(BotLoadTest.class);

	public static void main(String[] args) throws Exception {
		int bots = args.length > 0 ? Integer.parseInt(args[0]) : 30;
		int seconds = args.length > 1 ? Integer.parseInt(args[1]) : 20;
		int auctionCount = args.length > 2 ? Integer.parseInt(args[2]) : 3;
		String server = Settings.serverUrl();
		String run = Long.toString(System.currentTimeMillis() % 100000);

		log.info("Starting {} bots for {}s on {} auctions at {}", bots, seconds, auctionCount, server);

		// A seller bot lists the auctions; they end shortly after the bidding stops.
		GavelApi seller = loggedIn(server, "seller_" + run);
		List<Long> auctionIds = new ArrayList<>();
		for (int i = 0; i < auctionCount; i++) {
			AuctionView a = seller.createAuction(new NewAuctionRequest("Bot item " + (i + 1) + " (run " + run + ")",
					100L, null, 100L, (long) seconds + 15)).get();
			auctionIds.add(a.id);
		}

		// Every bot keeps the newest version of every auction it hears about.
		Map<Long, AuctionView> latest = new ConcurrentHashMap<>();
		AtomicInteger accepted = new AtomicInteger();
		AtomicInteger rejected = new AtomicInteger();
		AtomicInteger errors = new AtomicInteger();
		CountDownLatch startGun = new CountDownLatch(1);
		long stopAt = System.currentTimeMillis() + seconds * 1000L;
		List<Thread> threads = new ArrayList<>();

		for (int b = 0; b < bots; b++) {
			GavelApi c = loggedIn(server, "bot" + b + "_" + run);
			c.onAuctionEvent(v -> latest.merge(v.id, v, (old, nu) -> nu.version > old.version ? nu : old));
			c.deposit(1_000_000).get();   // $10,000 each
			Thread t = new Thread(() -> {
				try {
					startGun.await();   // everyone starts at the same instant
					while (System.currentTimeMillis() < stopAt) {
						long auctionId = auctionIds.get(ThreadLocalRandom.current().nextInt(auctionIds.size()));
						AuctionView v = latest.get(auctionId);
						long min = v == null ? 100 : v.minimumBidCents();
						try {
							c.placeBid(auctionId, min + 100L * ThreadLocalRandom.current().nextInt(3))
									.get(10, TimeUnit.SECONDS);
							accepted.incrementAndGet();
						} catch (ExecutionException e) {
							if (e.getCause() instanceof GavelApi.RequestFailed f && f.status() == 400) {
								rejected.incrementAndGet();   // outbid, too low, or not enough money
							} else {
								errors.incrementAndGet();
								log.warn("Bid failed: {}", e.getCause().toString());
							}
						}
					}
				} catch (Exception e) {
					errors.incrementAndGet();
					log.warn("Bot stopped early: {}", e.toString());
				} finally {
					c.close();
				}
			}, "bot-" + b);
			threads.add(t);
			t.start();
		}

		startGun.countDown();
		for (Thread t : threads) {
			t.join();
		}
		seller.close();
		log.info("Bids accepted: {}, rejected: {}, errors: {}", accepted, rejected, errors);

		try (Database db = Settings.openMainDatabase()) {
			boolean ok = CheckInvariants.report(new InvariantChecker().check(db));
			System.exit(ok ? 0 : 1);
		}
	}

	/** Registers a new bot user and logs it in. */
	private static GavelApi loggedIn(String server, String name) throws Exception {
		GavelApi.register(server, name, "botpassword").get();
		return GavelApi.login(server, name, "botpassword").get();
	}
}
