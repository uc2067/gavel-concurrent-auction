package gavel.server.web;

import java.sql.SQLException;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import gavel.common.WalletView;
import gavel.server.service.Account;
import gavel.server.service.AuctionHouse;
import gavel.common.api.ApiTypes.DepositRequest;

/**
 * The logged-in user's wallet.
 *
 * <p>Notice the {@code Account who} parameter: it is filled by {@code AccountResolver} from the
 * Authorization header. If there is no valid token it is null, and AuctionHouse refuses with
 * "Please log in first", which becomes HTTP 401.
 */
@RestController
@RequestMapping("/api/wallet")
public class WalletController {

	private final AuctionHouse house;

	public WalletController(AuctionHouse house) {
		this.house = house;
	}

	/** GET /api/wallet: {"userId","username","role","balanceCents","heldCents"}. */
	@GetMapping
	public WalletView wallet(Account who) throws SQLException {
		return house.wallet(who);
	}

	/**
	 * POST /api/wallet/deposit {"amountCents":10000}: adds play money and returns the new wallet.
	 * The same new wallet is also pushed over the WebSocket to every open window of this user,
	 * so a second window logged in as the same user updates too.
	 */
	@PostMapping("/deposit")
	public WalletView deposit(Account who, @RequestBody DepositRequest body) throws SQLException {
		return house.deposit(who, Inputs.required(body.amountCents(), "amountCents"));
	}
}
