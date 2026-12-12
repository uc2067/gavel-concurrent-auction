package gavel.server.web;

import java.sql.SQLException;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import gavel.common.AuctionView;
import gavel.server.service.Account;
import gavel.server.service.AuctionHouse;
import gavel.common.api.ApiTypes.BidRequest;
import gavel.common.api.ApiTypes.BidResponse;
import gavel.common.api.ApiTypes.NewAuctionRequest;

/**
 * Auctions over REST. Each method is a thin translation to one {@link AuctionHouse} method:
 *
 * <pre>
 *   GET  /api/auctions              every auction, open ones first
 *   GET  /api/auctions/{id}         one auction
 *   POST /api/auctions              list a new item
 *   POST /api/auctions/{id}/bids    place a bid
 *   POST /api/auctions/{id}/cancel  admin: cancel
 * </pre>
 *
 * <h2>REST style in brief</h2>
 * The URL names a thing (a "resource": the auctions collection, auction 7, the bids of auction
 * 7) and the HTTP method says what to do with it: GET reads and never changes anything, POST
 * creates or triggers something. Status codes carry the outcome: 200 OK, 201 Created,
 * 400 Bad Request, 401 Unauthorized, 403 Forbidden, 404 Not Found.
 *
 * <p>The answer to a bid does not contain the new price. The new price reaches every client,
 * including the bidder, as a live AUCTION_EVENT over the WebSocket, so every window shows the
 * same thing at the same time.
 */
@RestController
@RequestMapping("/api/auctions")
public class AuctionController {

	private final AuctionHouse house;

	public AuctionController(AuctionHouse house) {
		this.house = house;
	}

	/** GET /api/auctions: every auction, open ones first (ending soonest first). */
	@GetMapping
	public List<AuctionView> list(Account who) throws SQLException {
		return house.listAuctions(who);
	}

	/**
	 * GET /api/auctions/7: one auction, or 404. {@code @PathVariable("id")} takes the {id} part of
	 * the URL. The name is written out so it works even if the compiler drops parameter names.
	 */
	@GetMapping("/{id}")
	public AuctionView one(Account who, @PathVariable("id") long id) throws SQLException {
		return house.auction(who, id);
	}

	/** POST /api/auctions {"title","startPriceCents","durationSeconds",...}: lists an item. 201 Created. */
	@PostMapping
	@ResponseStatus(HttpStatus.CREATED)
	public AuctionView create(Account who, @RequestBody NewAuctionRequest body) throws SQLException {
		return house.createAuction(who, body.title(),
				Inputs.required(body.startPriceCents(), "startPriceCents"), body.reserveCents(),
				body.minIncrementCents(), Inputs.required(body.durationSeconds(), "durationSeconds"));
	}

	/** POST /api/auctions/7/bids {"amountCents":6100,"clientBidId":"..."}: places a bid. */
	@PostMapping("/{id}/bids")
	public BidResponse bid(Account who, @PathVariable("id") long id, @RequestBody BidRequest body) throws SQLException {
		boolean duplicate = house.placeBid(who, id, Inputs.required(body.amountCents(), "amountCents"),
				body.clientBidId());
		return new BidResponse(duplicate);
	}

	/** POST /api/auctions/7/cancel: admin only, ends the auction without a sale. 204 No Content. */
	@PostMapping("/{id}/cancel")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void cancel(Account who, @PathVariable("id") long id) throws SQLException {
		house.cancelAuction(who, id);
	}
}
