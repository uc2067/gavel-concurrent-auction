package gavel.server.events;

/**
 * Anything that can receive live events: one connected client window.
 *
 * <p>{@code gavel.server.live.WebSocketSink} (a JavaFX window connected over a WebSocket)
 * implements it, and so does a tiny fake in {@code AuctionHouseTest} that just records what it
 * receives. {@link EventPublisher} only knows this interface, never the concrete classes. That is
 * why the tests can check "who gets which event" without opening a single connection.
 * (This is the "program to an interface" idea, and a small example of the Observer pattern.)
 */
public interface EventSink {

	/**
	 * Delivers one event, already serialized as a single line of JSON.
	 *
	 * <p><b>Contract:</b> must be thread-safe (many server threads publish at once) and must
	 * <b>not block</b>. The publisher calls this for every client in a loop, so one slow client
	 * must never hold up the others. Implementations put the line in a queue (or a buffered
	 * sender) and return immediately; if the client cannot keep up, they disconnect it.
	 */
	void send(String jsonLine);
}
