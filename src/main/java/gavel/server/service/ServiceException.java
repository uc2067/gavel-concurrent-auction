package gavel.server.service;

/**
 * A request was refused for a reason the user should see: "Bid must be at least $61.00",
 * "Not enough money", "Admins only", and so on.
 *
 * <p><b>Why an unchecked (Runtime) exception?</b> It is thrown from deep inside a database
 * transaction lambda. {@link gavel.server.db.Database#inTransaction} catches it, rolls the
 * transaction back (so a refused bid leaves no trace) and rethrows it unchanged. The protocol
 * layer at the top then turns it into an error answer. The message is always safe to show to
 * the user; it never contains stack traces or SQL.
 *
 * <p><b>Reason:</b> each refusal carries a {@link Reason}, which {@code ApiErrors} (the web
 * layer) maps to an HTTP status code: 400 Bad Request, 401 Unauthorized, 403 Forbidden or
 * 404 Not Found. The service layer never mentions HTTP; the mapping lives in one place.
 */
public class ServiceException extends RuntimeException {

	private static final long serialVersionUID = 1L;

	/** Why the request was refused. */
	public enum Reason {
		/** The request is understood but not allowed by the rules (bid too low, bad input...). */
		INVALID,
		/** The caller is not logged in (or the login expired). */
		UNAUTHENTICATED,
		/** The caller is logged in but not allowed to do this (not an admin). */
		FORBIDDEN,
		/** The thing asked for does not exist. */
		NOT_FOUND
	}

	private final Reason reason;

	/** A refusal of the most common kind: {@link Reason#INVALID}. */
	public ServiceException(String message) {
		this(Reason.INVALID, message);
	}

	public ServiceException(Reason reason, String message) {
		super(message);
		this.reason = reason;
	}

	public Reason reason() {
		return reason;
	}
}
