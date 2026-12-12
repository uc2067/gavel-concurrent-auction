package gavel.common.api;

import java.util.List;

import gavel.common.WalletView;

/**
 * The JSON shapes of the REST API, as Java records. Shared by the server (Spring turns JSON into
 * these and back) and the JavaFX client (which sends and reads the same records), so both sides
 * always agree on field names.
 *
 * <p>When a controller method has a parameter like {@code @RequestBody BidRequest body}, Spring
 * uses Jackson to turn the request's JSON, e.g. {@code {"amountCents":6100,"clientBidId":"..."}},
 * into a BidRequest record: each JSON field fills the record component with the same name.
 * Returned records are turned back into JSON the same way.
 *
 * <p>Numbers are the wrapper type {@code Long}, not {@code long}, on purpose: if a client
 * leaves a field out, Jackson sets it to null and the controller answers "Missing amountCents"
 * (see {@code Inputs.required}). A primitive would silently become 0.
 *
 * <p>All records are nested in this one class only to keep the small types together in one
 * file; each is still a normal public type ({@code ApiTypes.BidRequest}).
 */
public final class ApiTypes {

	private ApiTypes() {
	}

	/** Body of POST /api/register and POST /api/login. */
	public record Credentials(String username, String password) {
	}

	/** Answer to a successful login: the token for later requests, and the user's wallet. */
	public record LoginResponse(String token, WalletView wallet) {
	}

	/** Body of POST /api/wallet/deposit. */
	public record DepositRequest(Long amountCents) {
	}

	/** Body of POST /api/auctions. reserveCents and minIncrementCents may be left out. */
	public record NewAuctionRequest(String title, Long startPriceCents, Long reserveCents,
			Long minIncrementCents, Long durationSeconds) {
	}

	/** Body of POST /api/auctions/{id}/bids. clientBidId makes a retried request safe. */
	public record BidRequest(Long amountCents, String clientBidId) {
	}

	/** Answer to a bid. duplicate = true means it was a retry and nothing changed. */
	public record BidResponse(boolean duplicate) {
	}

	/** Body of PUT /api/admin/users/{username}/suspended. */
	public record SuspendRequest(boolean suspended) {
	}

	/** Every error answer has this shape: {"error":"Bid must be at least $61.00"}. */
	public record ErrorResponse(String error) {
	}

	/** Answer to GET /api/admin/invariants: ok is true when every correctness rule holds. */
	public record InvariantReport(boolean ok, List<String> problems) {
	}
}
