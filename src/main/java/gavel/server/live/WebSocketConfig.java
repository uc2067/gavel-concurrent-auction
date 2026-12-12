package gavel.server.live;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * Turns on WebSocket support and puts {@link LiveSocketHandler} at the path {@code /ws}.
 *
 * <p><b>Allowed origins.</b> A web page on any site could try to open a WebSocket to this
 * server; browsers send the page's site in the Origin header. We accept only localhost pages.
 * Java clients send no Origin header at all, and Spring lets those through. Because the
 * WebSocket also requires a valid token, this is only a second, belt-and-braces check.
 *
 * <p>Plain WebSockets are used rather than STOMP (a messaging protocol layered on top). Gavel
 * only ever pushes two kinds of JSON event, so the extra layer would add complexity on both
 * sides without adding anything we need.
 */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {

	private final LiveSocketHandler handler;

	public WebSocketConfig(LiveSocketHandler handler) {
		this.handler = handler;
	}

	@Override
	public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
		registry.addHandler(handler, "/ws")
				.setAllowedOriginPatterns("http://localhost:*", "http://127.0.0.1:*");
	}
}
