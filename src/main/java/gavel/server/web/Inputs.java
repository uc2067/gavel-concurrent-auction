package gavel.server.web;

import gavel.server.service.ServiceException;

/** Small input checks shared by the controllers. */
final class Inputs {

	private Inputs() {
	}

	/**
	 * Returns the value, or refuses the request with "Missing name" (HTTP 400). Request records use
	 * {@code Long} so a missing JSON field arrives as null and can be reported, instead of
	 * silently becoming 0.
	 */
	static long required(Long value, String name) {
		if (value == null) {
			throw new ServiceException("Missing " + name);
		}
		return value;
	}
}
