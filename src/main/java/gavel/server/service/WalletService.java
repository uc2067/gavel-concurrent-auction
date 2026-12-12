package gavel.server.service;

import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import gavel.common.WalletView;
import gavel.server.db.Database;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.server.db.UserRow;

/**
 * Wallets: adding play money and reading a user's balance.
 *
 * <p>Gavel uses play money, so "deposit" just adds to the balance. It still follows the same
 * rules as real money: the user row is locked while it changes, and every change is written
 * to the ledger in the same transaction.
 */
@Service
public class WalletService {

	private static final Logger log = LoggerFactory.getLogger(WalletService.class);

	/** At most $1,000,000 of play money per deposit (written with _ separators for readability). */
	public static final long MAX_DEPOSIT_CENTS = 1_000_000_00L;

	private final Database db;
	private final UserDao users;
	private final LedgerDao ledger;

	public WalletService(Database db, UserDao users, LedgerDao ledger) {
		this.db = db;
		this.users = users;
		this.ledger = ledger;
	}

	/**
	 * Adds play money to a wallet.
	 *
	 * <p>The user row is locked first ({@code lockById}). If the same user deposits from two
	 * windows at the same instant, the second transaction waits for the first to commit, then
	 * reads the already-increased balance. Both deposits count; none is lost.
	 *
	 * @return the wallet after the deposit
	 */
	public WalletView deposit(long userId, long amountCents) throws SQLException {
		if (amountCents <= 0 || amountCents > MAX_DEPOSIT_CENTS) {
			throw new ServiceException("Deposit must be between $0.01 and $1,000,000");
		}
		return db.inTransaction(c -> {
			UserRow u = users.lockById(c, userId);
			if (u == null) {
				throw new ServiceException(ServiceException.Reason.NOT_FOUND, "No such user");
			}
			if (u.suspended) {
				throw new ServiceException(ServiceException.Reason.FORBIDDEN, "This account is suspended");
			}
			users.updateMoney(c, userId, u.balanceCents + amountCents, u.heldCents);
			ledger.insert(c, userId, "DEPOSIT", amountCents, null);
			log.debug("User {} deposited {} cents", userId, amountCents);
			return toView(users.findById(c, userId));
		});
	}

	/** Reads a wallet (no lock needed: it only reads committed data). */
	public WalletView wallet(long userId) throws SQLException {
		UserRow u = db.read(c -> users.findById(c, userId));
		if (u == null) {
			throw new ServiceException(ServiceException.Reason.NOT_FOUND, "No such user");
		}
		return toView(u);
	}

	/** Copies the safe-to-share fields of a user row into a WalletView (no password hash). */
	public static WalletView toView(UserRow u) {
		WalletView w = new WalletView();
		w.userId = u.id;
		w.username = u.username;
		w.role = u.role;
		w.balanceCents = u.balanceCents;
		w.heldCents = u.heldCents;
		return w;
	}
}
