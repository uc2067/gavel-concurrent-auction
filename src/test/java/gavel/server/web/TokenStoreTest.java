package gavel.server.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import gavel.server.service.Account;

/**
 * Unit tests for web login tokens. No database or server needed.
 *
 * <p>Expiry is tested with a fake clock ({@link MutableClock}) that the test moves forward by
 * hand, so "12 hours later" takes no time at all. Passing the clock in through the constructor
 * is what makes this possible (another benefit of dependency injection).
 */
@DisplayName("TokenStore")
class TokenStoreTest {

	/** A clock whose time only changes when the test says so. */
	static final class MutableClock extends Clock {
		Instant now = Instant.parse("2026-12-01T10:00:00Z");

		@Override
		public Instant instant() {
			return now;
		}

		@Override
		public ZoneOffset getZone() {
			return ZoneOffset.UTC;
		}

		@Override
		public Clock withZone(java.time.ZoneId zone) {
			return this;
		}
	}

	private final MutableClock clock = new MutableClock();
	private final TokenStore store = new TokenStore(Duration.ofHours(1), clock);
	private final Account alice = new Account(1, "alice", "USER");

	@Test
	@DisplayName("a fresh token finds its account, and tokens are long and unique")
	void issueAndFind() {
		String t1 = store.issue(alice);
		String t2 = store.issue(alice);
		assertEquals(alice, store.find(t1));
		assertNotEquals(t1, t2);
		assertTrue(t1.length() >= 43, "32 random bytes in Base64 are 43 characters");
	}

	@ParameterizedTest(name = "token \"{0}\" is rejected")
	@NullAndEmptySource
	@ValueSource(strings = { "   ", "made-up-token" })
	void unknownTokens(String token) {
		store.issue(alice);
		assertNull(store.find(token));
	}

	@Test
	@DisplayName("an unused token expires; using it keeps it alive (sliding expiry)")
	void slidingExpiry() {
		String kept = store.issue(alice);
		String idle = store.issue(alice);
		clock.now = clock.now.plus(Duration.ofMinutes(50));
		assertEquals(alice, store.find(kept));          // used at 50 min: now valid until 110 min
		clock.now = clock.now.plus(Duration.ofMinutes(20));
		assertNull(store.find(idle), "idle for 70 minutes: expired");
		assertEquals(alice, store.find(kept), "used 20 minutes ago: still valid");
	}

	@Test
	@DisplayName("logout and suspension remove tokens at once")
	void revoke() {
		String t = store.issue(alice);
		String other = store.issue(new Account(2, "bob", "USER"));
		store.revoke(t);
		assertNull(store.find(t));
		String again = store.issue(alice);
		store.revokeUser("alice");
		assertNull(store.find(again));
		assertEquals("bob", store.find(other).username());
	}
}
