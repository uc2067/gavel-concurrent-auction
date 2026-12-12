package gavel.server.service;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Base64;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.mindrot.jbcrypt.BCrypt;

/**
 * Turns passwords into hashes that are safe to store, and checks a typed password against
 * a stored hash. Gavel never stores or logs a password itself.
 *
 * <h2>Two layers</h2>
 * <ol>
 *   <li><b>Pepper (HMAC-SHA256):</b> the password is first mixed with a secret key, the
 *       "pepper", which lives only in application.properties on the server, never in the database.
 *       Someone who steals only the database cannot even start guessing passwords, because
 *       every guess needs the pepper too.</li>
 *   <li><b>BCrypt with a per-user salt:</b> BCrypt is deliberately slow (the "cost" factor:
 *       cost 10 means 2^10 rounds), which makes guessing millions of passwords per second
 *       impossible. A random salt is generated for every user and stored inside the hash, so
 *       two users with the same password still get different hashes, and precomputed
 *       "rainbow tables" are useless.</li>
 * </ol>
 *
 * <p>Why HMAC before BCrypt and Base64 after? BCrypt only looks at the first 72 bytes of its
 * input. HMAC-SHA256 always outputs 32 bytes (44 characters in Base64), so long passwords are
 * not silently cut short and the pepper always applies.
 *
 * <p>Thread-safe: it only holds final fields, and a new {@link Mac} is created per call
 * ({@code Mac} objects themselves are not thread-safe).
 */
public final class PasswordHasher {

	private final byte[] pepper;
	private final int cost;

	/**
	 * @param pepper server-side secret from application.properties (gavel.security.pepper)
	 * @param cost   BCrypt cost factor; 10 in production, 4 in tests so they run fast
	 */
	public PasswordHasher(String pepper, int cost) {
		this.pepper = pepper.getBytes(StandardCharsets.UTF_8);
		this.cost = cost;
	}

	/** Returns a new hash for storing. Slow on purpose (tens of milliseconds at cost 10). */
	public String hash(String password) {
		return BCrypt.hashpw(peppered(password), BCrypt.gensalt(cost));
	}

	/**
	 * True if the typed password matches the stored hash. BCrypt reads the salt and cost from
	 * the stored hash itself, so old hashes keep working if the cost setting changes later.
	 */
	public boolean matches(String password, String storedHash) {
		return BCrypt.checkpw(peppered(password), storedHash);
	}

	/** HMAC-SHA256(pepper, password), encoded as Base64 text. */
	private String peppered(String password) {
		try {
			Mac mac = Mac.getInstance("HmacSHA256");
			mac.init(new SecretKeySpec(pepper, "HmacSHA256"));
			byte[] out = mac.doFinal(password.getBytes(StandardCharsets.UTF_8));
			return Base64.getEncoder().encodeToString(out);
		} catch (GeneralSecurityException e) {
			// HmacSHA256 is guaranteed to exist in every Java runtime, so this cannot really happen.
			throw new IllegalStateException(e);
		}
	}
}
