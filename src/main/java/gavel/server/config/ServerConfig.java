package gavel.server.config;

import java.sql.SQLException;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import gavel.server.db.AuctionDao;
import gavel.server.db.BidDao;
import gavel.server.db.Database;
import gavel.server.db.LedgerDao;
import gavel.server.db.UserDao;
import gavel.server.service.AuctionService;
import gavel.server.service.PasswordHasher;

/**
 * Beans that need values from the settings, so Spring cannot build them from constructor
 * types alone.
 *
 * <h2>{@code @Bean} vs {@code @Service}</h2>
 * Classes like {@code AuthService} are marked {@code @Service}: every constructor parameter is
 * another bean, so Spring can build them by itself. The three objects below also need plain
 * values (a URL, a pepper, a number of seconds), so they are built here by hand in a
 * {@code @Bean} method. Spring calls each method once at start-up and keeps the result as a bean.
 * The method parameters are themselves injected (for example {@link GavelProperties}).
 */
@Configuration
public class ServerConfig {

	/**
	 * The MySQL connection pool. {@code destroyMethod = "close"} makes Spring close the pool when
	 * the server stops. The tables are created here, before any other bean can use the database.
	 */
	@Bean(destroyMethod = "close")
	public Database database(GavelProperties props) throws SQLException {
		GavelProperties.Db d = props.db();
		Database db = new Database(d.url(), d.user(), d.password(), d.poolSize());
		db.applySchema();
		return db;
	}

	/** Password hashing with the pepper and cost from the settings. */
	@Bean
	public PasswordHasher passwordHasher(GavelProperties props) {
		return new PasswordHasher(props.security().pepper(), props.security().bcryptCost());
	}

	/** Bidding, escrow and settlement. Row locks are on unless gavel.unsafe=true (demo only). */
	@Bean
	public AuctionService auctionService(Database db, UserDao users, AuctionDao auctions, BidDao bids,
			LedgerDao ledger, GavelProperties props) {
		return new AuctionService(db, users, auctions, bids, ledger,
				props.auction().antiSnipeSeconds(), !props.unsafe());
	}
}
