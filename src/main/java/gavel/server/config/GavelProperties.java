package gavel.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Every Gavel setting, read from {@code application.properties} (keys starting with "gavel.").
 *
 * <p>{@code @ConfigurationProperties(prefix = "gavel")} tells Spring Boot to fill this record at
 * start-up: {@code gavel.db.url} goes to {@code db().url()}, {@code gavel.security.bcrypt-cost} to
 * {@code security().bcryptCost()} (Spring accepts kebab-case in the file for camelCase in Java),
 * and so on. Any setting can be overridden when starting, for example
 * {@code --gavel.unsafe=true} or {@code --server.port=9090}.
 *
 * <p>Why a typed record instead of reading strings everywhere? A typo in a key or a wrong type
 * ("ten" for a number) fails once, at start-up, with a clear message, instead of somewhere deep
 * in the code later. And the whole configuration is visible in one place.
 *
 * <p>Java records are immutable, so the settings cannot be changed by accident while running.
 */
@ConfigurationProperties(prefix = "gavel")
public record GavelProperties(Db db, Security security, Auction auction, Admin admin, int tokenHours,
		boolean unsafe) {

	/** MySQL connection: JDBC URL, login, and how many connections the pool keeps open. */
	public record Db(String url, String user, String password, int poolSize) {
	}

	/** Password hashing: the server-side secret ("pepper") and the BCrypt cost factor. */
	public record Security(String pepper, int bcryptCost) {
	}

	/** Auction rules: a bid in the last N seconds extends the end to N seconds from now. */
	public record Auction(int antiSnipeSeconds) {
	}

	/** The admin account created on the very first start. */
	public record Admin(String username, String password) {
	}
}
