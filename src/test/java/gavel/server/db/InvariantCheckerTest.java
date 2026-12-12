package gavel.server.db;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import gavel.server.service.AuctionService;
import gavel.server.service.AuthService;
import gavel.server.service.PasswordHasher;
import gavel.server.service.WalletService;
import gavel.support.TestDatabase;

// The checker is only useful if it really catches mistakes. Each test builds a correct state,
// then breaks the data directly with SQL (as a bug would) and expects that rule to be reported.
@Tag("database")
@DisplayName("InvariantChecker catches broken data")
class InvariantCheckerTest {

	private static Database db;
	private static AuctionService auctions;
	private static AuthService auth;
	private static WalletService wallets;
	private final InvariantChecker checker = new InvariantChecker();

	private long seller;
	private long buyer;
	private long auction;

	@BeforeAll
	static void connect() {
		db = TestDatabase.open(5);
		UserDao users = new UserDao();
		auth = new AuthService(db, users, new PasswordHasher("test-pepper", 4));
		wallets = new WalletService(db, users, new LedgerDao());
		auctions = new AuctionService(db, users, new AuctionDao(), new BidDao(), new LedgerDao(), 30, true);
	}

	@AfterAll
	static void disconnect() {
		if (db != null) {
			db.close();
		}
	}

	// A small, correct world: one seller, one buyer leading one auction at $15.
	@BeforeEach
	void buildValidState() throws SQLException {
		db.resetSchema();
		seller = auth.register("seller", "secret1");
		buyer = auth.register("buyer", "secret1");
		wallets.deposit(buyer, 100_00);
		auction = auctions.createAuction(seller, "Lamp", 10_00, null, 1_00, 600);
		auctions.placeBid(buyer, auction, 10_00, "b1");
		auctions.placeBid(buyer, auction, 15_00, "b2");
	}

	@Test
	@DisplayName("a correct database passes every rule")
	void validStatePasses() throws SQLException {
		List<String> problems = checker.check(db);
		assertTrue(problems.isEmpty(), problems.toString());
	}

	@Test
	@DisplayName("money appearing from nowhere breaks 'money conserved'")
	void createdMoney() throws SQLException {
		sql("UPDATE users SET balance_cents = balance_cents + 500 WHERE id = " + buyer);
		assertReported("Money conserved", "Wallet matches ledger");
	}

	@Test
	@DisplayName("escrow released without a ledger entry breaks 'escrow matches bids'")
	void escrowDrift() throws SQLException {
		sql("UPDATE users SET held_cents = held_cents - 500, balance_cents = balance_cents + 500 WHERE id = " + buyer);
		assertReported("Escrow matches bids", "Wallet matches ledger");
	}

	@Test
	@DisplayName("a lower bid accepted after a higher one breaks 'bids rise by the minimum step'")
	void bidThatDidNotRise() throws SQLException {
		sql("INSERT INTO bids (auction_id, bidder_id, amount_cents, client_bid_id) VALUES (" + auction + ", " + buyer
				+ ", 1200, 'rogue')");
		assertReported("Bids rise by the minimum step", "Auction shows its last bid");
	}

	@Test
	@DisplayName("a second payment for one sale breaks 'exactly-once settlement'")
	void doubleSettlement() throws SQLException {
		sql("UPDATE auctions SET ends_at_ms = 0 WHERE id = " + auction);   // 0 = long ago
		auctions.closeIfExpired(auction);
		sql("INSERT INTO ledger (user_id, kind, amount_cents, auction_id) VALUES (" + buyer + ", 'PAYMENT', 1500, "
				+ auction + ")");
		assertReported("Exactly-once settlement");
	}

	private void sql(String statement) throws SQLException {
		db.inTransaction(c -> {
			try (Statement s = c.createStatement()) {
				return s.executeUpdate(statement);
			}
		});
	}

	private void assertReported(String... rules) throws SQLException {
		List<String> problems = checker.check(db);
		for (String rule : rules) {
			assertTrue(problems.stream().anyMatch(p -> p.startsWith(rule + " BROKEN")),
					"expected '" + rule + "' to be reported, got " + problems);
		}
	}
}
