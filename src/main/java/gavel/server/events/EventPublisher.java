package gavel.server.events;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import gavel.common.AuctionView;
import gavel.common.LiveEvents;
import gavel.common.WalletView;

/**
 * Pushes live events to every connected client window.
 *
 * <ul>
 *   <li><b>Auction events</b> (new listing, new bid, closed, cancelled) go to <b>everyone</b>,
 *       so every screen shows the same price within milliseconds.</li>
 *   <li><b>Wallet events</b> go only to the windows of that wallet's owner. Your balance is
 *       private; nobody else's screen receives it. A user can be logged in from several windows
 *       at once, so each user id maps to a <i>set</i> of sinks.</li>
 * </ul>
 *
 * <h2>Thread safety</h2>
 * Clients connect and disconnect on their own threads while bids publish events from other
 * threads. Plain HashSet/HashMap would throw ConcurrentModificationException or lose entries
 * under that load. {@link ConcurrentHashMap} and {@code ConcurrentHashMap.newKeySet()} allow
 * safe concurrent adds, removes and iteration without one big lock.
 *
 * <h2>JSON</h2>
 * Each event is turned into JSON <b>once</b> with Jackson's {@link ObjectMapper} (the same one
 * Spring uses for REST answers, injected by Spring), and the same string is handed to every
 * sink. Format: {@code {"type":"AUCTION_EVENT","auction":{...}}} or
 * {@code {"type":"WALLET_EVENT","wallet":{...}}}.
 */
@Component
public class EventPublisher {

	private final ObjectMapper json;
	/** Everyone connected (all logged in, since the WebSocket requires a token). */
	private final Set<EventSink> sinks = ConcurrentHashMap.newKeySet();
	/** Sinks grouped by user id, for private wallet events. */
	private final Map<Long, Set<EventSink>> byUser = new ConcurrentHashMap<>();

	public EventPublisher(ObjectMapper json) {
		this.json = json;
	}

	/** A client connected: it will now receive auction events. */
	public void add(EventSink sink) {
		sinks.add(sink);
	}

	/** The client belongs to {@code userId}: it will now also receive that user's wallet events. */
	public void loggedIn(EventSink sink, long userId) {
		// computeIfAbsent is atomic on ConcurrentHashMap: two logins at once still share one set.
		byUser.computeIfAbsent(userId, k -> ConcurrentHashMap.newKeySet()).add(sink);
	}

	/** A client disconnected: stop sending it anything. Safe to call more than once. */
	public void remove(EventSink sink) {
		sinks.remove(sink);
		for (Set<EventSink> set : byUser.values()) {
			set.remove(sink);
		}
	}

	/** How many client windows are connected right now. */
	public int connectedCount() {
		return sinks.size();
	}

	/** Tells everyone that an auction changed. */
	public void auctionChanged(AuctionView view) {
		if (view == null) {
			return;
		}
		String line = toJson(Map.of("type", LiveEvents.AUCTION_EVENT, "auction", view));
		for (EventSink s : sinks) {
			s.send(line);
		}
	}

	/** Tells only the owner's windows that their wallet changed. */
	public void walletChanged(WalletView wallet) {
		Set<EventSink> set = byUser.get(wallet.userId);
		if (set == null || set.isEmpty()) {
			return;   // owner not connected anywhere: nothing to do
		}
		String line = toJson(Map.of("type", LiveEvents.WALLET_EVENT, "wallet", wallet));
		for (EventSink s : set) {
			s.send(line);
		}
	}

	private String toJson(Object event) {
		try {
			return json.writeValueAsString(event);
		} catch (JsonProcessingException e) {
			throw new IllegalStateException("Could not serialize event", e);   // cannot happen for our own types
		}
	}
}
