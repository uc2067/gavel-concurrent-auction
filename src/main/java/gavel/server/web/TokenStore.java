package gavel.server.web;

import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import gavel.server.config.GavelProperties;
import gavel.server.service.Account;

/**
 * Remembers who is logged in, using <b>bearer tokens</b>.
 *
 * <h2>Why tokens?</h2>
 * HTTP is stateless: each request is separate, and unlike a TCP socket there is no open
 * connection that "is" the user. So after a successful login the server creates a long random
 * string (the token), remembers {@code token -> Account}, and gives it to the client. The
 * client sends it back on every request in the header {@code Authorization: Bearer <token>}.
 * Whoever holds ("bears") the token is treated as that user, so it must be unguessable.
 *
 * <h2>How the token is made</h2>
 * 32 random bytes from {@link SecureRandom} (a cryptographically strong generator, unlike
 * {@code java.util.Random} whose output can be predicted), encoded as URL-safe Base64 so it can
 * also travel in the WebSocket URL. 32 bytes = 256 bits: guessing one is hopeless.
 *
 * <h2>Expiry</h2>
 * A token expires after {@code hours} without use ("sliding" expiry: each use pushes the expiry
 * forward). Logging out or being suspended removes it at once.
 *
 * <h2>Why not JWT?</h2>
 * A JWT is a signed token the server does not need to store. That helps when many servers share
 * the load, but it cannot be revoked instantly (e.g. on suspension) without extra machinery.
 * Gavel runs as one server, so a simple in-memory map is simpler, safer and easy to explain.
 * The trade-off: tokens are forgotten when the server restarts, so users log in again.
 *
 * <p>{@code @Component}: Spring creates one TokenStore and shares it between the controllers,
 * the AccountResolver and the WebSocket handler.
 *
 * <p>Thread-safe: requests from many users arrive on many threads, so the map is a
 * {@link ConcurrentHashMap} and each entry is an immutable record that is replaced, not changed.
 */
@Component
public class TokenStore {

	private static final Logger log = LoggerFactory.getLogger(TokenStore.class);

	/** One remembered login: who, and until when the token is valid. Immutable. */
	private record Entry(Account account, Instant expiresAt) {
	}

	private final SecureRandom random = new SecureRandom();
	private final Map<String, Entry> tokens = new ConcurrentHashMap<>();
	private final Duration lifetime;
	private final Clock clock;

	/**
	 * The constructor Spring uses: tokens last {@code gavel.token-hours} hours without use.
	 * {@code @Autowired} tells Spring which constructor to call, because this class has two.
	 */
	@Autowired
	public TokenStore(GavelProperties props) {
		this(Duration.ofHours(props.tokenHours()), Clock.systemUTC());
	}

	/** Lets tests pass a fake clock to check expiry without waiting hours. */
	TokenStore(Duration lifetime, Clock clock) {
		this.lifetime = lifetime;
		this.clock = clock;
	}

	/** Creates a new token for a user who just logged in. */
	public String issue(Account account) {
		removeExpired();
		byte[] bytes = new byte[32];
		random.nextBytes(bytes);
		String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
		tokens.put(token, new Entry(account, clock.instant().plus(lifetime)));
		log.info("Web login for {} ({} active web sessions)", account.username(), tokens.size());
		return token;
	}

	/**
	 * Returns the Account for a token, or null if the token is missing, unknown or expired.
	 * A valid token's expiry is pushed forward (sliding expiry).
	 */
	public Account find(String token) {
		if (token == null || token.isBlank()) {
			return null;
		}
		Entry e = tokens.get(token);
		if (e == null) {
			return null;
		}
		Instant now = clock.instant();
		if (e.expiresAt().isBefore(now)) {
			tokens.remove(token);
			return null;
		}
		tokens.put(token, new Entry(e.account(), now.plus(lifetime)));
		return e.account();
	}

	/** Logs out one token. */
	public void revoke(String token) {
		if (token != null) {
			tokens.remove(token);
		}
	}

	/** Logs a user out everywhere on the web (used when an admin suspends them). */
	public void revokeUser(String username) {
		tokens.values().removeIf(e -> e.account().username().equals(username));
	}

	/** Number of tokens currently remembered (for logs and tests). */
	public int size() {
		return tokens.size();
	}

	/** Drops expired tokens so the map does not grow forever. Cheap, runs on each new login. */
	private void removeExpired() {
		Instant now = clock.instant();
		tokens.values().removeIf(e -> e.expiresAt().isBefore(now));
	}
}
