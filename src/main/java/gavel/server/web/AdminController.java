package gavel.server.web;

import java.sql.SQLException;
import java.util.List;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import gavel.server.service.Account;
import gavel.server.service.AuctionHouse;
import gavel.common.api.ApiTypes.InvariantReport;
import gavel.common.api.ApiTypes.SuspendRequest;

/**
 * Admin-only actions: suspending users and checking correctness. The admin check itself is
 * inside AuctionHouse (403 Forbidden for anyone else), so this controller cannot forget it.
 */
@RestController
@RequestMapping("/api/admin")
public class AdminController {

	private final AuctionHouse house;
	private final TokenStore tokens;

	public AdminController(AuctionHouse house, TokenStore tokens) {
		this.house = house;
		this.tokens = tokens;
	}

	/**
	 * PUT /api/admin/users/bob/suspended {"suspended":true}: suspends or un-suspends a user.
	 * PUT (not POST) because it sets a value to a given state; doing it twice has the same effect.
	 * A suspended user is also logged out of the web straight away.
	 */
	@PutMapping("/users/{username}/suspended")
	@ResponseStatus(HttpStatus.NO_CONTENT)
	public void suspend(Account who, @PathVariable("username") String username, @RequestBody SuspendRequest body)
			throws SQLException {
		house.setSuspended(who, username, body.suspended());
		if (body.suspended()) {
			tokens.revokeUser(username);
		}
	}

	/**
	 * GET /api/admin/invariants: runs every correctness rule against the live database.
	 * Answers {"ok":true,"problems":[]} when everything holds. The admin's "Check correctness"
	 * menu item in the app calls this, which makes the proof visible during a demo.
	 */
	@GetMapping("/invariants")
	public InvariantReport invariants(Account who) throws SQLException {
		List<String> problems = house.checkInvariants(who);
		return new InvariantReport(problems.isEmpty(), problems);
	}
}
