package gavel.server.live;

import java.net.URI;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.util.UriComponentsBuilder;

import gavel.server.service.Account;
import gavel.server.service.AuctionHouse;
import gavel.server.web.TokenStore;

/**
 * Live updates for the JavaFX windows: the endpoint {@code ws://host:8080/ws?token=...}.
 *
 * <h2>What a WebSocket is</h2>
 * Normal HTTP is request then response, and then the exchange is over: the server cannot speak
 * first. A WebSocket starts as an HTTP request that asks to "upgrade" the connection; after that
 * the same TCP connection stays open and <b>either side can send messages at any time</b>. That
 * is exactly what live bidding needs: the server pushes each new price the moment it commits.
 * The client side is Java's own {@code java.net.http.WebSocket} (see {@code GavelApi}).
 *
 * <h2>What travels on it</h2>
 * Only server-to-client events: {@code {"type":"AUCTION_EVENT","auction":{...}}} and
 * {@code {"type":"WALLET_EVENT","wallet":{...}}}. Actions (bids, deposits) go over REST.
 *
 * <h2>Login</h2>
 * The login token travels in the URL ({@code ?token=...}). (Browsers cannot add headers to a
 * WebSocket request, so this is the usual convention, and it keeps the client simple.) If it is missing or invalid the connection is closed at once
 * with code 1008 (policy violation).
 *
 * <p>Spring calls the methods below on its own threads: {@link #afterConnectionEstablished}
 * when a window connects, {@link #afterConnectionClosed} when it leaves.
 */
@Component
public class LiveSocketHandler extends TextWebSocketHandler implements DisposableBean {

	private static final Logger log = LoggerFactory.getLogger(LiveSocketHandler.class);

	/** Key under which each session's sink is stored in the session's attribute map. */
	private static final String SINK = "gavel.sink";

	private final AuctionHouse house;
	private final TokenStore tokens;

	/**
	 * Shared threads that write queued events to clients (see WebSocketSink). A cached pool
	 * creates threads when needed and lets idle ones die after 60 s. Daemon threads never keep
	 * the JVM alive on their own.
	 */
	private final ExecutorService writers = Executors.newCachedThreadPool(r -> {
		Thread t = new Thread(r, "ws-writer");
		t.setDaemon(true);
		return t;
	});

	public LiveSocketHandler(AuctionHouse house, TokenStore tokens) {
		this.house = house;
		this.tokens = tokens;
	}

	/** A window connected: check its token, then subscribe it to live events. */
	@Override
	public void afterConnectionEstablished(WebSocketSession session) throws Exception {
		Account who = tokens.find(tokenFrom(session.getUri()));
		if (who == null) {
			log.info("WebSocket refused: missing or expired token");
			session.close(CloseStatus.POLICY_VIOLATION.withReason("Please log in first"));
			return;
		}
		WebSocketSink sink = new WebSocketSink(session, writers);
		session.getAttributes().put(SINK, sink);
		house.events().add(sink);                 // receives every auction event from now on
		house.events().loggedIn(sink, who.id());  // and this user's own wallet events
		log.info("Live connection for {} ({} live clients in total)", who.username(),
				house.events().connectedCount());
	}

	/** A window disconnected (closed, network lost, or we closed it): stop sending to it. */
	@Override
	public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
		Object sink = session.getAttributes().get(SINK);
		if (sink instanceof WebSocketSink s) {   // pattern matching for instanceof (Java 16+)
			house.events().remove(s);
			s.close(status);
		}
	}

	/**
	 * Clients do not need to send anything, but a "ping" text is answered with "pong" so a client
	 * can check that the connection is alive. The reply goes through the session directly because
	 * it is sent on this connection's own receiving thread.
	 */
	@Override
	protected void handleTextMessage(WebSocketSession session, TextMessage message) throws Exception {
		if ("ping".equals(message.getPayload())) {
			Object sink = session.getAttributes().get(SINK);
			if (sink instanceof WebSocketSink s) {
				s.send("{\"type\":\"PONG\"}");
			}
		}
	}

	/** Reads the token=... query parameter from the connection URL. */
	private static String tokenFrom(URI uri) {
		if (uri == null) {
			return null;
		}
		return UriComponentsBuilder.fromUri(uri).build().getQueryParams().getFirst("token");
	}

	/** Called by Spring on shutdown (DisposableBean): stops the writer threads. */
	@Override
	public void destroy() {
		writers.shutdownNow();
	}
}
