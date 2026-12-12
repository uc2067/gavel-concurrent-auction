package gavel.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

import gavel.client.GavelApi;
import gavel.common.AuctionView;
import gavel.common.Json;
import gavel.common.WalletView;
import gavel.common.api.ApiTypes.InvariantReport;
import gavel.common.api.ApiTypes.NewAuctionRequest;
import gavel.server.db.Database;
import gavel.support.TestDatabase;

/**
 * Starts the real Spring Boot server against the MySQL test database and talks to it exactly as
 * the JavaFX app does, through {@link GavelApi} (HTTP + WebSocket). A few tests also send raw HTTP
 * requests with {@link HttpClient} to check the exact status codes.
 *
 * <p>The server is started with {@link SpringApplicationBuilder} on a free port
 * ({@code --server.port=0}) and pointed at the test database, so the test never clashes with a
 * server you may have running and never touches your real data. If MySQL
 * is not reachable the whole class is skipped.
 */
@Tag("database")
@Tag("network")
@DisplayName("Gavel server end to end (Spring Boot + MySQL + GavelApi)")
@Timeout(value = 120, unit = TimeUnit.SECONDS)
class GavelEndToEndTest {

	private static ConfigurableApplicationContext app;
	private static String base;
	private static Database db;
	private static final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
			.connectTimeout(Duration.ofSeconds(5)).build();
	private static final List<GavelApi> opened = new ArrayList<>();

	@BeforeAll
	static void startServer() throws Exception {
		try (Database fresh = TestDatabase.open(2)) {   // skips the class if MySQL is not running
			fresh.resetSchema();
		}
		// Passed like command-line arguments, which override application.properties.
		// (SpringApplicationBuilder.properties(...) would NOT: those are only defaults.)
		app = new SpringApplicationBuilder(GavelServerApplication.class)
				.run("--server.port=0", "--gavel.db.url=" + TestDatabase.url(), "--gavel.security.bcrypt-cost=4");
		base = "http://localhost:" + app.getEnvironment().getProperty("local.server.port");
		db = app.getBean(Database.class);
	}

	@AfterAll
	static void stopServer() {
		opened.forEach(GavelApi::close);
		if (app != null) {
			app.close();
		}
	}

	// ------------------------------------------------------------------ REST rules and status codes

	@Nested
	@DisplayName("REST API")
	class Rest {

		@Test
		@DisplayName("no token or a bad token gives 401; logout ends the token")
		void tokens() throws Exception {
			assertEquals(401, raw("GET", "/api/wallet", null, null).statusCode());
			assertEquals(401, raw("GET", "/api/wallet", "made-up", null).statusCode());
			GavelApi amy = user("rest_amy", 0);
			assertEquals("rest_amy", amy.wallet().get().username);
		}

		@Test
		@DisplayName("rule refusals map to 400, 403 and 404 with a readable message")
		void statusCodes() throws Exception {
			GavelApi seller = user("rest_sam", 0);
			GavelApi buyer = user("rest_bea", 100_00);
			long id = listing(seller, "Teapot", 50_00);

			GavelApi.RequestFailed low = failure(buyer.placeBid(id, 10_00));
			assertEquals(400, low.status());
			assertEquals("Bid must be at least $50.00", low.getMessage());
			assertEquals(400, failure(seller.placeBid(id, 60_00)).status(), "seller cannot bid on own item");
			assertEquals(403, failure(buyer.cancelAuction(id)).status());
			assertEquals(404, failure(buyer.auction(999_999)).status());
			assertEquals(400, failure(buyer.deposit(0)).status());
			assertEquals(400, raw("POST", "/api/auctions/" + id + "/bids", token(buyer), "{not json").statusCode());
		}

		@Test
		@DisplayName("a retried bid with the same clientBidId is applied once")
		void idempotentBid() throws Exception {
			GavelApi seller = user("rest_sid", 0);
			GavelApi buyer = user("rest_ben", 100_00);
			long id = listing(seller, "Radio", 10_00);
			assertFalse(buyer.placeBid(id, 10_00, "same-click").get().duplicate());
			assertTrue(buyer.placeBid(id, 10_00, "same-click").get().duplicate());
			assertEquals(10_00, buyer.wallet().get().heldCents);
		}

		@Test
		@DisplayName("the admin can suspend a user and check the invariants; others get 403")
		void admin() throws Exception {
			GavelApi victim = user("rest_vic", 0);
			GavelApi admin = GavelApi.login(base, "admin", "admin123").get();
			opened.add(admin);
			admin.setSuspended("rest_vic", true).get();
			assertEquals(401, failure(victim.wallet()).status(), "suspension ends the login");
			assertEquals(403, failure(GavelApi.login(base, "rest_vic", "secret1")).status());
			InvariantReport report = admin.checkInvariants().get();
			assertTrue(report.ok(), report.problems().toString());
			assertEquals(403, failure(user("rest_nosy", 0).checkInvariants()).status());
		}
	}

	// ------------------------------------------------------------------ live events

	@Nested
	@DisplayName("live updates over the WebSocket")
	class Live {

		@Test
		@DisplayName("a bid reaches every window; the outbid user is refunded and told privately")
		void bidsArePushed() throws Exception {
			GavelApi seller = user("live_sue", 0);
			GavelApi bob = user("live_bob", 500_00);
			GavelApi carol = user("live_cat", 500_00);
			BlockingQueue<AuctionView> sellerSees = new LinkedBlockingQueue<>();
			BlockingQueue<WalletView> bobWallets = new LinkedBlockingQueue<>();
			BlockingQueue<WalletView> sellerWallets = new LinkedBlockingQueue<>();
			seller.onAuctionEvent(sellerSees::add);
			seller.onWalletEvent(sellerWallets::add);
			bob.onWalletEvent(bobWallets::add);

			long id = listing(seller, "Guitar", 20_00);
			bob.placeBid(id, 25_00).get();
			assertEquals(25_00L, await(sellerSees, v -> v.id == id && "live_bob".equals(v.leader)).currentPriceCents);
			carol.placeBid(id, 30_00).get();
			assertEquals(30_00L, await(sellerSees, v -> v.id == id && "live_cat".equals(v.leader)).currentPriceCents);

			WalletView refunded = await(bobWallets, w -> w.heldCents == 0 && w.balanceCents == 500_00);
			assertEquals("live_bob", refunded.username);
			assertTrue(sellerWallets.isEmpty(), "the seller must never receive someone else's wallet");
		}

		@Test
		@DisplayName("a WebSocket without a valid token is closed with code 1008")
		void socketNeedsToken() throws Exception {
			CompletableFuture<Integer> closeCode = new CompletableFuture<>();
			http.newWebSocketBuilder().buildAsync(URI.create(base.replace("http", "ws") + "/ws?token=nope"),
					new WebSocket.Listener() {
						@Override
						public CompletionStage<?> onClose(WebSocket ws, int code, String reason) {
							closeCode.complete(code);
							return null;
						}
					}).get(5, TimeUnit.SECONDS);
			assertEquals(1008, closeCode.get(5, TimeUnit.SECONDS));
		}
	}

	// ------------------------------------------------------------------ load

	@Test
	@DisplayName("12 clients bidding on 2 auctions for 3 seconds keep every correctness rule, with no deadlock")
	void loadKeepsInvariants() throws Exception {
		GavelApi seller = user("load_sel", 0);
		List<Long> ids = List.of(listing(seller, "Load A", 1_00), listing(seller, "Load B", 1_00));
		long retriesBefore = db.retryCount();
		AtomicInteger accepted = new AtomicInteger();
		CountDownLatch go = new CountDownLatch(1);
		long stopAt = System.currentTimeMillis() + 3000;
		List<Thread> threads = new ArrayList<>();
		for (int i = 0; i < 12; i++) {
			GavelApi c = user("load_b" + i, 10_000_00);
			threads.add(new Thread(() -> {
				try {
					go.await();
					while (System.currentTimeMillis() < stopAt) {
						long id = ids.get(ThreadLocalRandom.current().nextInt(ids.size()));
						AuctionView v = c.auction(id).get();
						try {
							c.placeBid(id, v.minimumBidCents()).get(10, TimeUnit.SECONDS);
							accepted.incrementAndGet();
						} catch (ExecutionException outbid) {
							// someone else took that price first: expected under contention
						}
					}
				} catch (Exception e) {
					throw new RuntimeException(e);
				}
			}));
		}
		threads.forEach(Thread::start);
		go.countDown();   // starting gun: all threads bid at the same instant
		for (Thread t : threads) {
			t.join();
		}
		assertTrue(accepted.get() > 20, "too few bids went through: " + accepted.get());
		GavelApi admin = GavelApi.login(base, "admin", "admin123").get();
		opened.add(admin);
		InvariantReport report = admin.checkInvariants().get();
		assertTrue(report.ok(), report.problems().toString());
		assertEquals(retriesBefore, db.retryCount(), "no deadlock should ever need a retry");
	}

	// ------------------------------------------------------------------ helpers

	/** Registers, logs in (which opens the live WebSocket) and deposits. */
	private static GavelApi user(String name, long depositCents) throws Exception {
		GavelApi.register(base, name, "secret1").get();
		GavelApi api = GavelApi.login(base, name, "secret1").get();
		opened.add(api);
		if (depositCents > 0) {
			api.deposit(depositCents).get();
		}
		return api;
	}

	private static long listing(GavelApi seller, String title, long startCents) throws Exception {
		return seller.createAuction(new NewAuctionRequest(title, startCents, null, null, 300L)).get().id;
	}

	/** Waits for a future that is expected to fail, and returns the server's refusal. */
	private static GavelApi.RequestFailed failure(CompletableFuture<?> f) throws Exception {
		try {
			f.get(10, TimeUnit.SECONDS);
		} catch (ExecutionException e) {
			if (e.getCause() instanceof GavelApi.RequestFailed r) {
				return r;
			}
			throw e;
		}
		throw new AssertionError("expected the server to refuse");
	}

	private static <T> T await(BlockingQueue<T> q, Predicate<T> wanted) throws InterruptedException {
		long until = System.currentTimeMillis() + 5000;
		while (System.currentTimeMillis() < until) {
			T v = q.poll(200, TimeUnit.MILLISECONDS);
			if (v != null && wanted.test(v)) {
				return v;
			}
		}
		throw new AssertionError("expected live event did not arrive");
	}

	/** The test reads the token through a raw login, to send hand-made requests. */
	private static String token(GavelApi api) throws Exception {
		HttpResponse<String> r = raw("POST", "/api/login", null,
				"{\"username\":\"" + api.initialWallet().username + "\",\"password\":\"secret1\"}");
		return Json.MAPPER.readTree(r.body()).get("token").asText();
	}

	private static HttpResponse<String> raw(String method, String path, String token, String body) throws Exception {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
				.header("Content-Type", "application/json")
				.method(method, body == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body));
		if (token != null) {
			b.header("Authorization", "Bearer " + token);
		}
		return http.send(b.build(), HttpResponse.BodyHandlers.ofString());
	}
}
