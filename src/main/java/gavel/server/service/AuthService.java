package gavel.server.service;

import java.sql.SQLException;
import java.util.regex.Pattern;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import gavel.server.db.Database;
import gavel.server.db.UserDao;
import gavel.server.db.UserRow;

/**
 * Accounts: registering, logging in, and creating the first admin.
 *
 * <p>This class only checks identities. It does not remember who is logged in: that is the job
 * of {@code TokenStore} in the web layer. Keeping the two apart means this class can be tested
 * without any HTTP at all.
 *
 * <p>{@code @Service} tells Spring to create one instance and pass it to whoever needs it.
 * Its constructor asks for a Database, a UserDao and a PasswordHasher; Spring finds those beans
 * and passes them in. This is <b>constructor injection</b>: the class never creates its own
 * dependencies, so a test can pass different ones (a test database, a fast hasher).
 */
@Service
public class AuthService {

	private static final Logger log = LoggerFactory.getLogger(AuthService.class);

	/** 3 to 20 letters, digits or underscores. Keeps names readable and safe to display. */
	private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9_]{3,20}");

	private final Database db;
	private final UserDao users;
	private final PasswordHasher hasher;

	public AuthService(Database db, UserDao users, PasswordHasher hasher) {
		this.db = db;
		this.users = users;
		this.hasher = hasher;
	}

	/** Creates a normal USER account and returns its id. */
	public long register(String username, String password) throws SQLException {
		return createUser(username, password, "USER");
	}

	/**
	 * Checks a username and password and returns the user.
	 *
	 * <p>The error message is the same whether the username does not exist or the password is
	 * wrong. Saying "no such user" would let an attacker find out which usernames exist
	 * ("user enumeration"). Failed attempts are logged as warnings, but the password is not.
	 *
	 * @throws ServiceException if the credentials are wrong or the account is suspended
	 */
	public UserRow login(String username, String password) throws SQLException {
		UserRow u = db.read(c -> users.findByUsername(c, username == null ? "" : username));
		if (u == null || password == null || !hasher.matches(password, u.passwordHash)) {
			log.warn("Failed login for username '{}'", username);
			throw new ServiceException(ServiceException.Reason.UNAUTHENTICATED, "Invalid username or password");
		}
		if (u.suspended) {
			log.warn("Suspended user '{}' tried to log in", username);
			throw new ServiceException(ServiceException.Reason.FORBIDDEN, "This account is suspended");
		}
		return u;
	}

	/**
	 * Creates the admin account from application.properties on the very first start (when no admin
	 * exists yet). On later starts it does nothing, so changing the password in the file later
	 * does not reset an existing admin.
	 */
	public void ensureAdmin(String username, String password) throws SQLException {
		boolean exists = db.read(users::adminExists);
		if (!exists) {
			createUser(username, password, "ADMIN");
			log.info("Created admin account '{}'", username);
		}
	}

	private long createUser(String username, String password, String role) throws SQLException {
		if (username == null || !USERNAME.matcher(username).matches()) {
			throw new ServiceException("Username must be 3-20 letters, digits or _");
		}
		if (password == null || password.length() < 6) {
			throw new ServiceException("Password must be at least 6 characters");
		}
		// Hashing is slow on purpose, so it happens BEFORE the transaction starts.
		// Doing it inside would keep a pooled connection busy doing nothing for that time.
		String hash = hasher.hash(password);
		try {
			long id = db.inTransaction(c -> users.insert(c, username, hash, role));
			log.info("Registered user '{}' (id {}, role {})", username, id, role);
			return id;
		} catch (SQLException e) {
			// We do not check "does the name exist?" first: two people registering the same name at
			// the same moment could both pass such a check. The UNIQUE constraint decides atomically,
			// and MySQL error 1062 (duplicate entry) tells us we lost that race.
			if (e.getErrorCode() == 1062) {
				throw new ServiceException("Username '" + username + "' is already taken");
			}
			throw e;
		}
	}
}
