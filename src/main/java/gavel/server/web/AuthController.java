package gavel.server.web;

import java.sql.SQLException;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import gavel.server.service.AuctionHouse;
import gavel.common.api.ApiTypes.Credentials;
import gavel.common.api.ApiTypes.LoginResponse;

/**
 * Registering, logging in and logging out over HTTP.
 *
 * <h2>Reading a Spring controller</h2>
 * <ul>
 *   <li>{@code @RestController}: Spring creates one instance and routes HTTP requests to its
 *       methods; whatever a method returns is written back as JSON.</li>
 *   <li>{@code @RequestMapping("/api")}: every path in this class starts with /api.</li>
 *   <li>{@code @PostMapping("/login")}: this method handles POST /api/login.</li>
 *   <li>{@code @RequestBody}: build this parameter from the JSON request body.</li>
 *   <li>{@code @ResponseStatus}: the HTTP status to send on success (default 200 OK).</li>
 * </ul>
 * Errors are not handled here: a thrown {@code ServiceException} travels up to
 * {@link ApiErrors}, which turns it into the right status code and an {@code {"error":...}} body.
 *
 * <p>Controllers run on the web server's worker threads, many at once. They hold no changing
 * state of their own (only final references to thread-safe beans), so that is safe.
 */
@RestController
@RequestMapping("/api")
public class AuthController {

	private final AuctionHouse house;
	private final TokenStore tokens;

	public AuthController(AuctionHouse house, TokenStore tokens) {
		this.house = house;
		this.tokens = tokens;
	}

	/** POST /api/register {"username","password"}: creates an account. 201 Created on success. */
	@PostMapping("/register")
	@ResponseStatus(HttpStatus.CREATED)
	public void register(@RequestBody Credentials body) throws SQLException {
		house.register(body.username(), body.password());
	}

	/** POST /api/login {"username","password"}: returns {"token":"...","wallet":{...}}. */
	@PostMapping("/login")
	public LoginResponse login(@RequestBody Credentials body) throws SQLException {
		AuctionHouse.LoginResult r = house.login(body.username(), body.password());
		return new LoginResponse(tokens.issue(r.account()), r.wallet());
	}

	/** POST /api/logout with the Authorization header: forgets that token. 204 No Content. */
	@PostMapping("/logout")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void logout(@RequestHeader(name = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
		tokens.revoke(AccountResolver.tokenOf(authorization));
	}
}
