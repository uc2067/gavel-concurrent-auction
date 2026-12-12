package gavel.server.service;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("PasswordHasher: BCrypt with a server-side pepper")
class PasswordHasherTest {

	private final PasswordHasher hasher = new PasswordHasher("pepper-one", 4);   // low cost keeps tests fast

	@Test
	@DisplayName("the stored hash is not the password and verifies it")
	void hashVerifies() {
		String hash = hasher.hash("secret1");
		assertFalse(hash.contains("secret1"));
		assertTrue(hasher.matches("secret1", hash));
	}

	@Test
	@DisplayName("a wrong password does not match")
	void wrongPasswordFails() {
		assertFalse(hasher.matches("secret2", hasher.hash("secret1")));
	}

	@Test
	@DisplayName("the same password hashes differently each time (per-user salt)")
	void saltMakesHashesDiffer() {
		assertNotEquals(hasher.hash("secret1"), hasher.hash("secret1"));
	}

	@Test
	@DisplayName("a stolen hash is useless without the server's pepper")
	void pepperIsRequired() {
		String hash = hasher.hash("secret1");
		PasswordHasher otherServer = new PasswordHasher("pepper-two", 4);
		assertFalse(otherServer.matches("secret1", hash));
	}
}
