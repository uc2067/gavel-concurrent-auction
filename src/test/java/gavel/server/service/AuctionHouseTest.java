package gavel.server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;

import gavel.common.AuctionView;
import gavel.common.Json;
import gavel.common.LiveEvents;
import gavel.server.db.AuctionDao;
import gavel.server.db.BidDao;
import gavel.server.db.Database;
import gavel.server.db.InvariantChecker;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.server.events.EventPublisher;
import gavel.server.events.EventSink;
import gavel.support.TestDatabase;

/**
 * Tests the back-end facade directly, with no web server: who may do what, and who gets which
 * live event. The objects are wired by hand here, exactly as Spring wires them in the server,
 * which shows that the business logic does not depend on Spring at all.
 *
 * <p>Instead of real sockets these tests use {@link RecordingSink}, a fake client that just
 * remembers every line it is sent. That is enough to check the rules of the
 * {@link gavel.server.events.EventPublisher}: auction events go to everyone, wallet events
 * only to the owner, and nothing at all is sent for a refused request.
 */
@Tag("database")
@DisplayName("AuctionHouse: permissions and live events")
class AuctionHouseTest {

	/** A fake connected client that records the JSON lines it receives. */
	static final class RecordingSink implements EventSink {
		final List<JsonNode> received = new CopyOnWriteArrayList<>();

		@Override
		public void send(String jsonLine) {
			try {
				received.add(Json.MAPPER.readTree(jsonLine));
			} catch (Exception e) {
				throw new AssertionError(e);
			}
		}

		long count(String type) {
			return received.stream().filter(m -> type.equals(m.path("type").asText())).count();
		}

		JsonNode last(String type) {
			JsonNode found = null;
			for (JsonNode m : received) {
				if (type.equals(m.path("type").asText())) {
					found = m;
				}
			}
			return found;
		}
	}

	private Database db;
	private AuctionHouse house;
	private Account alice;
	private Account bob;
	private Account carol;
	private final RecordingSink aliceSink = new RecordingSink();
	private final RecordingSink bobSink = new RecordingSink();
	private final RecordingSink carolSink = new RecordingSink();
	private final RecordingSink guestSink = new RecordingSink();   // connected but never logged in

	@BeforeEach
	void openHouse() throws Exception {
		db = TestDatabase.open(5);   // skips the test if MySQL is not running
		db.resetSchema();
		UserDao users = new UserDao();
		AuthService auth = new AuthService(db, users, new PasswordHasher("test-pepper", 4));
		auth.ensureAdmin("admin", "admin123");
		WalletService wallets = new WalletService(db, users, new LedgerDao());
		AuctionService auctions = new AuctionService(db, users, new AuctionDao(), new BidDao(), new LedgerDao(), 30, true);
		house = new AuctionHouse(db, users, auth, wallets, auctions, new EventPublisher(Json.MAPPER),
				new InvariantChecker());
		alice = user("alice", 0, aliceSink);
		bob = user("bob", 500_00, bobSink);
		carol = user("carol", 500_00, carolSink);
		house.events().add(guestSink);
	}

	@AfterEach
	void closeHouse() {
		if (db != null) {
			db.close();
		}
	}

	private Account user(String name, long depositCents, RecordingSink sink) throws Exception {
		house.register(name, "secret1");
		Account a = house.login(name, "secret1").account();
		house.events().add(sink);
		house.events().loggedIn(sink, a.id());
		if (depositCents > 0) {
			house.deposit(a, depositCents);
		}
		return a;
	}

	private long listing(String title, long startCents) throws Exception {
		return house.createAuction(alice, title, startCents, null, null, 300).id;
	}

	@Nested
	@DisplayName("live events")
	class Events {

		@Test
		@DisplayName("a new listing is pushed to every client, even one not logged in")
		void listingGoesToEveryone() throws Exception {
			listing("Lamp", 10_00);
			for (RecordingSink s : List.of(aliceSink, bobSink, carolSink, guestSink)) {
				assertEquals(1, s.count(LiveEvents.AUCTION_EVENT));
			}
		}

		@Test
		@DisplayName("after an outbid, wallet events reach only the two people whose money moved")
		void walletEventsArePrivate() throws Exception {
			long id = listing("Lamp", 10_00);
			house.placeBid(bob, id, 10_00, UUID.randomUUID().toString());
			long carolWalletsBefore = carolSink.count(LiveEvents.WALLET_EVENT);
			house.placeBid(carol, id, 11_00, UUID.randomUUID().toString());

			// bob was outbid: his escrow came back, and only he is told.
			JsonNode bobWallet = bobSink.last(LiveEvents.WALLET_EVENT).get("wallet");
			assertEquals(500_00, bobWallet.get("balanceCents").asLong());
			assertEquals(0, bobWallet.get("heldCents").asLong());
			assertEquals(carolWalletsBefore + 1, carolSink.count(LiveEvents.WALLET_EVENT));
			// alice (the seller) and the guest never see anyone else's wallet.
			assertEquals(0, aliceSink.count(LiveEvents.WALLET_EVENT));
			assertEquals(0, guestSink.count(LiveEvents.WALLET_EVENT));

			AuctionView seen = Json.MAPPER.treeToValue(guestSink.last(LiveEvents.AUCTION_EVENT).get("auction"),
					AuctionView.class);
			assertEquals("carol", seen.leader);
			assertEquals(11_00L, seen.currentPriceCents);
		}

		@Test
		@DisplayName("a refused bid publishes nothing (events only follow a commit)")
		void refusedBidSendsNothing() throws Exception {
			long id = listing("Lamp", 10_00);
			int before = guestSink.received.size();
			assertThrows(ServiceException.class, () -> house.placeBid(bob, id, 5_00, "too-low"));
			assertEquals(before, guestSink.received.size());
		}

		@Test
		@DisplayName("when time runs out the closer settles the sale once and tells winner and seller")
		void closingSettlesAndPublishes() throws Exception {
			long id = listing("Lamp", 10_00);
			house.placeBid(bob, id, 25_00, UUID.randomUUID().toString());
			db.inTransaction(c -> {
				new AuctionDao().expireNow(c, id);   // pretend the time is up
				return null;
			});
			assertEquals(1, house.closeExpiredAuctions());
			assertEquals(0, house.closeExpiredAuctions(), "a second run must not settle it again");
			AuctionView closed = Json.MAPPER.treeToValue(guestSink.last(LiveEvents.AUCTION_EVENT).get("auction"),
					AuctionView.class);
			assertEquals("CLOSED", closed.status);
			assertEquals("bob", closed.winner);
			assertEquals(25_00, aliceSink.last(LiveEvents.WALLET_EVENT).get("wallet").get("balanceCents").asLong());
			assertEquals(475_00, house.wallet(bob).balanceCents);
			assertEquals(0, house.wallet(bob).heldCents);
		}

		@Test
		@DisplayName("a disconnected client receives nothing more")
		void removedSinkIsSilent() throws Exception {
			house.events().remove(guestSink);
			listing("Lamp", 10_00);
			assertEquals(0, guestSink.count(LiveEvents.AUCTION_EVENT));
		}
	}

	@Nested
	@DisplayName("permissions")
	class Permissions {

		@Test
		@DisplayName("actions without a login are refused as UNAUTHENTICATED")
		void loginRequired() {
			ServiceException e = assertThrows(ServiceException.class, () -> house.listAuctions(null));
			assertEquals(ServiceException.Reason.UNAUTHENTICATED, e.reason());
			assertEquals("Please log in first", e.getMessage());
		}

		@Test
		@DisplayName("normal users cannot use admin actions (FORBIDDEN)")
		void adminOnly() throws Exception {
			long id = listing("Lamp", 10_00);
			ServiceException e = assertThrows(ServiceException.class, () -> house.cancelAuction(bob, id));
			assertEquals(ServiceException.Reason.FORBIDDEN, e.reason());
		}

		@Test
		@DisplayName("the admin can cancel, and the leader's escrow is refunded")
		void adminCancelRefunds() throws Exception {
			long id = listing("Lamp", 10_00);
			house.placeBid(bob, id, 20_00, UUID.randomUUID().toString());
			Account admin = house.login("admin", "admin123").account();
			house.cancelAuction(admin, id);
			assertEquals("CANCELLED", house.auction(bob, id).status);
			assertEquals(500_00, house.wallet(bob).balanceCents);
			assertTrue(house.checkInvariants(admin).isEmpty());
		}

		@Test
		@DisplayName("an unknown auction id is NOT_FOUND")
		void unknownAuction() {
			ServiceException e = assertThrows(ServiceException.class, () -> house.auction(bob, 999_999));
			assertEquals(ServiceException.Reason.NOT_FOUND, e.reason());
		}

		@Test
		@DisplayName("a retried bid (same client bid id) is applied only once")
		void duplicateBid() throws Exception {
			long id = listing("Lamp", 10_00);
			assertFalse(house.placeBid(bob, id, 10_00, "click-1"));
			assertTrue(house.placeBid(bob, id, 10_00, "click-1"));
			assertEquals(10_00, house.wallet(bob).heldCents);
		}
	}
}
