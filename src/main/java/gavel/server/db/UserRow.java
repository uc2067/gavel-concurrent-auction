package gavel.server.db;

/**
 * One row of the {@code users} table. Immutable, like {@link AuctionRow}.
 *
 * <p>This object contains the password hash, so it must never be sent to a client.
 * Services turn it into a {@link gavel.common.WalletView} (which has no hash) before
 * anything leaves the server.
 */
public final class UserRow {
	public final long id;
	public final String username;
	/** BCrypt hash of the peppered password. Never the password itself. */
	public final String passwordHash;
	/** USER or ADMIN. */
	public final String role;
	/** A suspended user cannot log in, bid, sell or deposit. */
	public final boolean suspended;
	/** Spendable money in cents. */
	public final long balanceCents;
	/** Money in escrow for bids this user leads, in cents. */
	public final long heldCents;

	public UserRow(long id, String username, String passwordHash, String role,
			boolean suspended, long balanceCents, long heldCents) {
		this.id = id;
		this.username = username;
		this.passwordHash = passwordHash;
		this.role = role;
		this.suspended = suspended;
		this.balanceCents = balanceCents;
		this.heldCents = heldCents;
	}

	public boolean isAdmin() {
		return "ADMIN".equals(role);
	}
}
