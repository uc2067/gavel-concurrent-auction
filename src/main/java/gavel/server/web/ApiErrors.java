package gavel.server.web;

import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

import gavel.server.service.ServiceException;
import gavel.common.api.ApiTypes.ErrorResponse;

/**
 * Turns exceptions thrown by any controller into proper HTTP error answers.
 *
 * <p>{@code @RestControllerAdvice} makes this class apply to every controller. Each
 * {@code @ExceptionHandler} method catches one kind of exception, from any controller, and
 * returns the response to send instead. Controllers can therefore just let exceptions fly, and
 * there is no try/catch in any controller.
 *
 * <p>Every error body has the same shape, {@code {"error":"message"}}, so the JavaFX client
 * needs only one piece of code to show errors (see {@code GavelApi}).
 *
 * <p>Security rule: rule refusals show their message; database and unexpected errors are logged
 * in full on the server, but the client only gets a generic text. Internal details (SQL, stack
 * traces) must never reach a client.
 */
@RestControllerAdvice
public class ApiErrors {

	private static final Logger log = LoggerFactory.getLogger(ApiErrors.class);

	/** A rule said no. The status code depends on the reason. */
	@ExceptionHandler(ServiceException.class)
	public ResponseEntity<ErrorResponse> refused(ServiceException e) {
		HttpStatus status = switch (e.reason()) {   // Java 14+ switch expression: each arrow yields a value
		case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;   // 401: log in first
		case FORBIDDEN -> HttpStatus.FORBIDDEN;            // 403: logged in, but not allowed
		case NOT_FOUND -> HttpStatus.NOT_FOUND;            // 404: no such thing
		case INVALID -> HttpStatus.BAD_REQUEST;            // 400: breaks a rule
		};
		log.debug("Web request refused ({}): {}", status.value(), e.getMessage());
		return ResponseEntity.status(status).body(new ErrorResponse(e.getMessage()));
	}

	/** The body was not valid JSON, or a field had the wrong type ("amountCents":"abc"). */
	@ExceptionHandler(HttpMessageNotReadableException.class)
	public ResponseEntity<ErrorResponse> unreadable(HttpMessageNotReadableException e) {
		return ResponseEntity.badRequest().body(new ErrorResponse("Bad request: not valid JSON"));
	}

	/** A path part had the wrong type, e.g. /api/auctions/abc. */
	@ExceptionHandler(MethodArgumentTypeMismatchException.class)
	public ResponseEntity<ErrorResponse> badPath(MethodArgumentTypeMismatchException e) {
		return ResponseEntity.badRequest().body(new ErrorResponse("Bad request: " + e.getName() + " is not valid"));
	}

	/** The database failed. Details go to the log only. */
	@ExceptionHandler(SQLException.class)
	public ResponseEntity<ErrorResponse> database(SQLException e) {
		log.error("Database error on a web request: {}", e.getMessage(), e);
		return ResponseEntity.internalServerError().body(new ErrorResponse("Server error, please try again"));
	}
}
