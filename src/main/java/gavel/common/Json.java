package gavel.common;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * The JSON settings the client (and the tests) use. The server uses Spring Boot's own
 * {@link ObjectMapper}; both are Jackson, so both sides read and write the same JSON.
 *
 * <p>One shared instance: an ObjectMapper is thread-safe once configured, and building one is
 * relatively expensive.
 *
 * <p>{@code FAIL_ON_UNKNOWN_PROPERTIES = false}: if the server one day adds a field the client
 * does not know yet, the client ignores it instead of failing. (Spring Boot configures its own
 * mapper the same way.)
 */
public final class Json {

	public static final ObjectMapper MAPPER = new ObjectMapper()
			.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

	private Json() {
	}
}
