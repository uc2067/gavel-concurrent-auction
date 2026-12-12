package gavel.common;

/**
 * Names of the live events the server pushes over the WebSocket. Shared by the server (which
 * sends them) and the JavaFX client (which reads them), so the two can never disagree on the
 * spelling.
 *
 * <p>Every event is one JSON text message:
 * <ul>
 *   <li>{@code {"type":"AUCTION_EVENT","auction":{...AuctionView...}}}: an auction changed (new
 *       listing, new bid, closed, cancelled). Sent to every connected window.</li>
 *   <li>{@code {"type":"WALLET_EVENT","wallet":{...WalletView...}}}: a wallet changed. Sent only
 *       to the windows of that wallet's owner.</li>
 * </ul>
 * Pushing events means no window has to ask "anything new?" again and again (polling).
 */
public final class LiveEvents {

	private LiveEvents() {
	}

	public static final String AUCTION_EVENT = "AUCTION_EVENT";
	public static final String WALLET_EVENT = "WALLET_EVENT";
}
