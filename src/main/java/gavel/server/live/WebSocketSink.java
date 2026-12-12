package gavel.server.live;

import java.io.IOException;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import gavel.server.events.EventSink;

/**
 * One client window connected over a WebSocket, seen by the publisher as just an
 * {@link EventSink}. It keeps two promises:
 * <ol>
 *   <li>{@link #send} never blocks the thread that publishes (someone else's bid);</li>
 *   <li>a client that cannot keep up is disconnected instead of using unlimited memory.</li>
 * </ol>
 *
 * <h2>How: a queue drained by at most one task at a time</h2>
 * Each sink has its own bounded queue. {@code send()} only adds to the queue. A drain task,
 * run on a shared thread pool, writes queued messages to the socket. The {@code draining} flag
 * (an {@link AtomicBoolean}) makes sure at most one drain task runs per sink at any moment,
 * which matters for two reasons:
 * <ul>
 *   <li>{@link WebSocketSession#sendMessage} is <b>not thread-safe</b>: two threads sending on
 *       one session at once can corrupt the stream;</li>
 *   <li>messages must arrive in the order they were published.</li>
 * </ul>
 * No thread is used while a client is idle; a pool thread is borrowed only while there is
 * something to send, so a thousand quiet connections cost almost nothing. ({@code compareAndSet(false, true)}
 * is an atomic "if it is false, set it to true and tell me I won": only one thread can win.)
 */
final class WebSocketSink implements EventSink {

	private static final Logger log = LoggerFactory.getLogger(WebSocketSink.class);

	private static final int QUEUE_LIMIT = 2000;

	private final WebSocketSession session;
	private final Executor writers;
	private final BlockingQueue<String> queue = new ArrayBlockingQueue<>(QUEUE_LIMIT);
	private final AtomicBoolean draining = new AtomicBoolean(false);
	private volatile boolean closed;

	WebSocketSink(WebSocketSession session, Executor writers) {
		this.session = session;
		this.writers = writers;
	}

	/** Queues one JSON event and returns immediately. Called by many threads at once. */
	@Override
	public void send(String jsonLine) {
		if (closed) {
			return;
		}
		if (!queue.offer(jsonLine)) {
			log.warn("Disconnecting slow client {} (outbound queue full)", session.getId());
			close(CloseStatus.SESSION_NOT_RELIABLE);
			return;
		}
		// Start a drain task unless one is already running for this sink.
		if (draining.compareAndSet(false, true)) {
			writers.execute(this::drain);
		}
	}

	/** Writes everything queued, in order. Only one drain runs per sink at a time. */
	private void drain() {
		try {
			while (true) {
				String line;
				while ((line = queue.poll()) != null) {
					session.sendMessage(new TextMessage(line));
				}
				draining.set(false);
				// A send() may have queued a message after our last poll() but before we cleared the
				// flag; that send() saw draining == true and did not start a task. So look once more,
				// and continue only if we win the flag back (otherwise another drain already has it).
				if (queue.isEmpty() || !draining.compareAndSet(false, true)) {
					return;
				}
			}
		} catch (IOException | RuntimeException e) {
			draining.set(false);
			log.debug("Could not send to client {}: {}", session.getId(), e.toString());
			close(CloseStatus.SERVER_ERROR);
		}
	}

	/** Closes the connection; the handler's afterConnectionClosed then removes this sink. */
	void close(CloseStatus status) {
		if (closed) {
			return;
		}
		closed = true;
		queue.clear();
		try {
			session.close(status);
		} catch (IOException e) {
			// already closed
		}
	}
}
