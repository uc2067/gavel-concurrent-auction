package gavel.client;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CompletionStage;
import java.util.function.Consumer;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;

import gavel.common.AuctionView;
import gavel.common.Json;
import gavel.common.LiveEvents;
import gavel.common.WalletView;
import gavel.common.api.ApiTypes.BidRequest;
import gavel.common.api.ApiTypes.BidResponse;
import gavel.common.api.ApiTypes.Credentials;
import gavel.common.api.ApiTypes.DepositRequest;
import gavel.common.api.ApiTypes.InvariantReport;
import gavel.common.api.ApiTypes.LoginResponse;
import gavel.common.api.ApiTypes.NewAuctionRequest;
import gavel.common.api.ApiTypes.SuspendRequest;

/**
 * The client side of the Gavel server: every REST call as a Java method, plus the live
 * WebSocket. Used by the JavaFX app, the bot load test and the end-to-end tests.
 *
 * <p>Built only on the JDK: {@link HttpClient} for requests and {@link WebSocket} for live
 * events (both in {@code java.net.http}, Java 11+), and Jackson for JSON. No Spring here.
 *
 * <h2>Asynchronous calls with CompletableFuture</h2>
 * Every method returns a {@link CompletableFuture} at once: a placeholder for an answer that
 * arrives later. The JavaFX UI thread must never wait for the network (the window would freeze),
 * so the UI attaches a callback ({@code whenComplete}) instead of waiting. Bots and tests that do
 * want to wait simply call {@code get()} or {@code join()}.
 *
 * <h2>Errors</h2>
 * If the server answers with an error status (400, 401, 403, 404, 500), the future fails with
 * {@link RequestFailed}, whose message is the server's {@code "error"} text, ready to show.
 *
 * <h2>Live events</h2>
 * After login, {@link #login} opens {@code ws://host:port/ws?token=...}. Every AUCTION_EVENT and
 * WALLET_EVENT is parsed and handed to the listener set with {@link #onAuctionEvent} or
 * {@link #onWalletEvent}. Listeners run on the HttpClient's background thread, not the JavaFX
 * thread, so the UI wraps its updates in {@code Platform.runLater}.
 */
public final class GavelApi implements AutoCloseable {

	/** The server refused a request; the message is the server's own error text. */
	public static final class RequestFailed extends RuntimeException {
		private static final long serialVersionUID = 1L;
		private final int status;

		public RequestFailed(int status, String message) {
			super(message);
			this.status = status;
		}

		/** The HTTP status code, e.g. 400 for a rule refusal or 401 when not logged in. */
		public int status() {
			return status;
		}
	}

	private final HttpClient http;
	private final String baseUrl;
	private final String token;
	private final WalletView wallet;
	private volatile WebSocket socket;
	private volatile boolean closed;

	// Listeners. volatile so a listener set on one thread is seen by the WebSocket thread.
	private volatile Consumer<AuctionView> auctionListener = v -> { };
	private volatile Consumer<WalletView> walletListener = w -> { };
	private volatile Runnable disconnectListener = () -> { };

	private GavelApi(HttpClient http, String baseUrl, String token, WalletView wallet) {
		this.http = http;
		this.baseUrl = baseUrl;
		this.token = token;
		this.wallet = wallet;
	}

	// ------------------------------------------------------------------ login

	/** Creates an account (no login yet). Completes normally on success. */
	public static CompletableFuture<Void> register(String baseUrl, String username, String password) {
		HttpClient http = newHttpClient();
		return send(http, post(baseUrl + "/api/register", null, new Credentials(username, password)))
				.thenApply(body -> null);
	}

	/**
	 * Logs in, then opens the live WebSocket. The returned GavelApi is ready to use: it holds the
	 * token for every later request, and live events start flowing as soon as listeners are set.
	 *
	 * @param baseUrl for example "http://localhost:8080"
	 */
	public static CompletableFuture<GavelApi> login(String baseUrl, String username, String password) {
		HttpClient http = newHttpClient();
		return send(http, post(baseUrl + "/api/login", null, new Credentials(username, password)))
				.thenApply(body -> read(body, LoginResponse.class))
				.thenCompose(r -> {
					GavelApi api = new GavelApi(http, baseUrl, r.token(), r.wallet());
					return api.openLiveSocket().thenApply(ws -> api);
				});
	}

	/** The wallet as it was at login. Later changes arrive as WALLET_EVENTs. */
	public WalletView initialWallet() {
		return wallet;
	}

	// ------------------------------------------------------------------ requests

	public CompletableFuture<WalletView> wallet() {
		return send(http, get("/api/wallet")).thenApply(b -> read(b, WalletView.class));
	}

	public CompletableFuture<WalletView> deposit(long amountCents) {
		return send(http, post(baseUrl + "/api/wallet/deposit", token, new DepositRequest(amountCents)))
				.thenApply(b -> read(b, WalletView.class));
	}

	public CompletableFuture<List<AuctionView>> listAuctions() {
		return send(http, get("/api/auctions")).thenApply(b -> read(b, new TypeReference<List<AuctionView>>() { }));
	}

	public CompletableFuture<AuctionView> auction(long id) {
		return send(http, get("/api/auctions/" + id)).thenApply(b -> read(b, AuctionView.class));
	}

	public CompletableFuture<AuctionView> createAuction(NewAuctionRequest listing) {
		return send(http, post(baseUrl + "/api/auctions", token, listing)).thenApply(b -> read(b, AuctionView.class));
	}

	/**
	 * Places a bid. A new random clientBidId (UUID) is attached to every call, so if this exact
	 * request were ever sent twice, the server would apply it only once.
	 */
	public CompletableFuture<BidResponse> placeBid(long auctionId, long amountCents) {
		return placeBid(auctionId, amountCents, UUID.randomUUID().toString());
	}

	/** Places a bid with a given clientBidId (tests use this to send a deliberate retry). */
	public CompletableFuture<BidResponse> placeBid(long auctionId, long amountCents, String clientBidId) {
		return send(http, post(baseUrl + "/api/auctions/" + auctionId + "/bids", token,
				new BidRequest(amountCents, clientBidId))).thenApply(b -> read(b, BidResponse.class));
	}

	/** Admin only. */
	public CompletableFuture<Void> cancelAuction(long auctionId) {
		return send(http, post(baseUrl + "/api/auctions/" + auctionId + "/cancel", token, null)).thenApply(b -> null);
	}

	/** Admin only. */
	public CompletableFuture<Void> setSuspended(String username, boolean suspended) {
		HttpRequest req = withToken(HttpRequest.newBuilder(URI.create(baseUrl + "/api/admin/users/"
				+ URLEncoder.encode(username, StandardCharsets.UTF_8) + "/suspended")))
				.header("Content-Type", "application/json")
				.PUT(HttpRequest.BodyPublishers.ofString(write(new SuspendRequest(suspended)))).build();
		return send(http, req).thenApply(b -> null);
	}

	/** Admin only: runs every correctness rule on the server's database. */
	public CompletableFuture<InvariantReport> checkInvariants() {
		return send(http, get("/api/admin/invariants")).thenApply(b -> read(b, InvariantReport.class));
	}

	// ------------------------------------------------------------------ live events

	public void onAuctionEvent(Consumer<AuctionView> listener) {
		this.auctionListener = listener;
	}

	public void onWalletEvent(Consumer<WalletView> listener) {
		this.walletListener = listener;
	}

	/** Called once if the live connection drops (server stopped, network lost). */
	public void onDisconnect(Runnable listener) {
		this.disconnectListener = listener;
	}

	public boolean isClosed() {
		return closed;
	}

	/** Logs out on the server (best effort) and closes the live connection. */
	@Override
	public void close() {
		if (closed) {
			return;
		}
		closed = true;
		try {
			send(http, post(baseUrl + "/api/logout", token, null)).exceptionally(e -> null);
		} catch (RuntimeException ignored) {
			// logging out is a courtesy; the token expires anyway
		}
		WebSocket ws = socket;
		if (ws != null) {
			ws.sendClose(WebSocket.NORMAL_CLOSURE, "bye").exceptionally(e -> null);
		}
	}

	/** Opens ws://.../ws?token=... and routes each message to the listeners. */
	private CompletableFuture<WebSocket> openLiveSocket() {
		String wsUrl = baseUrl.replaceFirst("^http", "ws") + "/ws?token="
				+ URLEncoder.encode(token, StandardCharsets.UTF_8);
		return http.newWebSocketBuilder().buildAsync(URI.create(wsUrl), new WebSocket.Listener() {
			/** A long message can arrive in several pieces; collect them until "last" is true. */
			private final StringBuilder partial = new StringBuilder();

			@Override
			public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
				partial.append(data);
				if (last) {
					handleEvent(partial.toString());
					partial.setLength(0);
				}
				ws.request(1);   // flow control: ask for the next message
				return null;
			}

			@Override
			public CompletionStage<?> onClose(WebSocket ws, int statusCode, String reason) {
				lost();
				return null;
			}

			@Override
			public void onError(WebSocket ws, Throwable error) {
				lost();
			}
		}).thenApply(ws -> {
			socket = ws;
			return ws;
		});
	}

	private void handleEvent(String text) {
		try {
			JsonNode msg = Json.MAPPER.readTree(text);
			String type = msg.path("type").asText();
			if (LiveEvents.AUCTION_EVENT.equals(type)) {
				auctionListener.accept(Json.MAPPER.treeToValue(msg.get("auction"), AuctionView.class));
			} else if (LiveEvents.WALLET_EVENT.equals(type)) {
				walletListener.accept(Json.MAPPER.treeToValue(msg.get("wallet"), WalletView.class));
			}
		} catch (IOException e) {
			// A message we cannot read is skipped; the next event or a reload brings the screen back in line.
		}
	}

	private void lost() {
		if (!closed) {
			closed = true;
			disconnectListener.run();
		}
	}

	// ------------------------------------------------------------------ HTTP plumbing

	private static HttpClient newHttpClient() {
		return HttpClient.newBuilder()
				.version(HttpClient.Version.HTTP_1_1)   // plain HTTP/1.1: no attempt to upgrade to HTTP/2 on every request
				.connectTimeout(Duration.ofSeconds(5)).build();
	}

	private HttpRequest get(String path) {
		return withToken(HttpRequest.newBuilder(URI.create(baseUrl + path))).GET().build();
	}

	private HttpRequest.Builder withToken(HttpRequest.Builder b) {
		return b.timeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + token);
	}

	/** A POST with a JSON body (or an empty body if body is null), with the token if given. */
	private static HttpRequest post(String url, String token, Object body) {
		HttpRequest.Builder b = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(15))
				.header("Content-Type", "application/json")
				.POST(body == null ? HttpRequest.BodyPublishers.noBody()
						: HttpRequest.BodyPublishers.ofString(write(body)));
		if (token != null) {
			b.header("Authorization", "Bearer " + token);
		}
		return b.build();
	}

	/**
	 * Sends asynchronously and checks the status. 2xx: the future completes with the body text.
	 * Anything else: it fails with RequestFailed carrying the server's error message.
	 */
	private static CompletableFuture<String> send(HttpClient http, HttpRequest req) {
		return http.sendAsync(req, HttpResponse.BodyHandlers.ofString())
				.handle((res, err) -> {
					if (err != null) {
						Throwable cause = err instanceof CompletionException && err.getCause() != null ? err.getCause() : err;
						if (cause instanceof ConnectException) {
							throw new RequestFailed(0, "Cannot reach the server at " + req.uri().getHost() + ":"
									+ req.uri().getPort() + ". Is GavelServerApplication running?");
						}
						throw new RequestFailed(0, "Network error: " + cause.getMessage());
					}
					if (res.statusCode() / 100 != 2) {
						throw new RequestFailed(res.statusCode(), errorText(res));
					}
					return res.body();
				});
	}

	/** Reads {"error":"..."} from an error answer, or falls back to the status code. */
	private static String errorText(HttpResponse<String> res) {
		try {
			JsonNode n = Json.MAPPER.readTree(res.body());
			if (n != null && n.hasNonNull("error")) {
				return n.get("error").asText();
			}
		} catch (IOException | RuntimeException ignored) {
			// not JSON
		}
		return "Request failed (HTTP " + res.statusCode() + ")";
	}

	private static String write(Object o) {
		try {
			return Json.MAPPER.writeValueAsString(o);
		} catch (IOException e) {
			throw new IllegalStateException(e);
		}
	}

	private static <T> T read(String body, Class<T> type) {
		try {
			return Json.MAPPER.readValue(body, type);
		} catch (IOException e) {
			throw new IllegalStateException("Unexpected answer from the server", e);
		}
	}

	private static <T> T read(String body, TypeReference<T> type) {
		try {
			return Json.MAPPER.readValue(body, type);
		} catch (IOException e) {
			throw new IllegalStateException("Unexpected answer from the server", e);
		}
	}
}
