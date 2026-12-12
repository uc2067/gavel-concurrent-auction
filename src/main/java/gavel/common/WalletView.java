package gavel.common;

/**
 * What a user sees about their own account and money. Sent after login, after a deposit,
 * and pushed live (WALLET_EVENT) whenever a bid, an outbid or a settlement changes it.
 *
 * <p>Gavel keeps two numbers per user:
 * <ul>
 *   <li><b>balance</b>: money the user can spend right now;</li>
 *   <li><b>held</b>: money locked in escrow because the user is currently the highest bidder
 *       somewhere. It is not spendable, but it still belongs to the user. If they are outbid it
 *       moves back to balance; if they win it is paid to the seller.</li>
 * </ul>
 * Escrow is what makes the auction honest: a bidder cannot bid money they do not have,
 * and cannot spend the same dollar on two auctions at once.
 */
public class WalletView {
	/** Database id of the user. */
	public long userId;
	/** Login name. */
	public String username;
	/** USER or ADMIN. */
	public String role;
	/** Spendable money in cents. */
	public long balanceCents;
	/** Money held in escrow for bids this user is currently leading, in cents. */
	public long heldCents;
}
