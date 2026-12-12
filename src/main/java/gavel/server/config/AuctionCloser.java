package gavel.server.config;

import java.sql.SQLException;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import gavel.server.service.AuctionHouse;

/**
 * Closes auctions when their time is up, using Spring's scheduler.
 *
 * <p>{@code @Scheduled(fixedDelay = 500)} makes Spring call {@link #closeExpired()} on a
 * background thread, waiting 500 ms <i>after</i> each run finishes before starting the next.
 * So runs never overlap even if one is slow. (Turned on by {@code @EnableScheduling} on
 * GavelServerApplication.)
 *
 * <p>The real work, and the "exactly once" guarantee, are in
 * {@link AuctionHouse#closeExpiredAuctions()}: each close re-checks the auction under its row
 * lock, so a late bid that extended it (anti-sniping) is respected, and no auction is ever paid
 * out twice.
 */
@Component
public class AuctionCloser {

	private static final Logger log = LoggerFactory.getLogger(AuctionCloser.class);

	private final AuctionHouse house;

	public AuctionCloser(AuctionHouse house) {
		this.house = house;
	}

	@Scheduled(fixedDelay = 500, initialDelay = 1000)
	public void closeExpired() {
		try {
			house.closeExpiredAuctions();
		} catch (SQLException | RuntimeException e) {
			// Never let an exception escape: log it and simply try again in 500 ms.
			log.error("Closing auctions failed: {}", e.getMessage(), e);
		}
	}
}
