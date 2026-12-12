package gavel.server.service;

/**
 * Who is making a request: the logged-in user's id, name and role.
 *
 * <p>The web layer keeps one of these per login token ({@code TokenStore}). Every {@link AuctionHouse} method that needs a logged-in user takes an
 * Account, so "who is asking" is always explicit and never a hidden global.
 *
 * <p>This is a Java <b>record</b> (Java 16+): a compact way to declare an immutable data
 * class. The compiler generates the constructor, the accessors {@code id()},
 * {@code username()}, {@code role()}, and {@code equals}, {@code hashCode} and
 * {@code toString}. Immutable means it is safe to share between threads.
 *
 * @param id       database id of the user
 * @param username login name
 * @param role     USER or ADMIN
 */
public record Account(long id, String username, String role) {

	/** True for administrators, who may cancel auctions and suspend users. */
	public boolean isAdmin() {
		return "ADMIN".equals(role);
	}
}
