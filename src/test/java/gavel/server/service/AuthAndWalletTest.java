package gavel.server.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.sql.SQLException;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import gavel.server.db.Database;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.support.TestDatabase;

@Tag("database")
@DisplayName("Accounts and wallets")
class AuthAndWalletTest {

	private static Database db;
	private static AuthService auth;
	private static WalletService wallets;
	private static final UserDao USERS = new UserDao();

	@BeforeAll
	static void connect() {
		db = TestDatabase.open(5);
		auth = new AuthService(db, USERS, new PasswordHasher("test-pepper", 4));
		wallets = new WalletService(db, USERS, new LedgerDao());
	}

	@AfterAll
	static void disconnect() {
		if (db != null) {
			db.close();
		}
	}

	@BeforeEach
	void clean() throws SQLException {
		db.resetSchema();
	}

	@Nested
	@DisplayName("registration")
	class Registration {

		@Test
		@DisplayName("a valid user can register and log in")
		void registerAndLogin() throws SQLException {
			long id = auth.register("alice", "secret1");
			assertEquals(id, auth.login("alice", "secret1").id);
			assertEquals("USER", auth.login("alice", "secret1").role);
		}

		@ParameterizedTest(name = "username \"{0}\" is rejected")
		@ValueSource(strings = { "ab", "has space", "bad!name", "abcdefghijklmnopqrstu" })
		void badUsernames(String name) {
			ServiceException e = assertThrows(ServiceException.class, () -> auth.register(name, "secret1"));
			assertTrue(e.getMessage().startsWith("Username must be"));
		}

		@Test
		@DisplayName("passwords shorter than 6 characters are rejected")
		void shortPassword() {
			assertThrows(ServiceException.class, () -> auth.register("alice", "12345"));
		}

		@Test
		@DisplayName("a taken username gets a clear message, not a database error")
		void duplicateUsername() throws SQLException {
			auth.register("alice", "secret1");
			ServiceException e = assertThrows(ServiceException.class, () -> auth.register("alice", "other99"));
			assertEquals("Username 'alice' is already taken", e.getMessage());
		}

		@Test
		@DisplayName("the admin account is created once, however often the server starts")
		void adminCreatedOnce() throws SQLException {
			auth.ensureAdmin("admin", "admin123");
			auth.ensureAdmin("admin", "admin123");
			assertEquals("ADMIN", auth.login("admin", "admin123").role);
		}
	}

	@Nested
	@DisplayName("login")
	class Login {

		@Test
		@DisplayName("wrong password and unknown user give the same message")
		void noUserEnumeration() throws SQLException {
			auth.register("alice", "secret1");
			String wrongPassword = assertThrows(ServiceException.class, () -> auth.login("alice", "nope123")).getMessage();
			String unknownUser = assertThrows(ServiceException.class, () -> auth.login("nobody", "secret1")).getMessage();
			assertEquals(wrongPassword, unknownUser);
		}

		@Test
		@DisplayName("a suspended account cannot log in")
		void suspendedCannotLogin() throws SQLException {
			auth.register("alice", "secret1");
			db.inTransaction(c -> USERS.setSuspended(c, "alice", true));
			ServiceException e = assertThrows(ServiceException.class, () -> auth.login("alice", "secret1"));
			assertEquals("This account is suspended", e.getMessage());
		}
	}

	@Nested
	@DisplayName("deposits")
	class Deposits {

		@Test
		@DisplayName("a deposit adds to the balance and nothing to escrow")
		void depositAdds() throws SQLException {
			long id = auth.register("alice", "secret1");
			wallets.deposit(id, 2500);
			assertEquals(4000, wallets.deposit(id, 1500).balanceCents);
			assertEquals(0, wallets.wallet(id).heldCents);
		}

		@ParameterizedTest(name = "a deposit of {0} cents is refused")
		@ValueSource(longs = { 0, -100, WalletService.MAX_DEPOSIT_CENTS + 1 })
		void outOfRange(long cents) throws SQLException {
			long id = auth.register("alice", "secret1");
			assertThrows(ServiceException.class, () -> wallets.deposit(id, cents));
			assertEquals(0, wallets.wallet(id).balanceCents);
		}
	}
}
