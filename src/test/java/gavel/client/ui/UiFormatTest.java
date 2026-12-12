package gavel.client.ui;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import gavel.common.AuctionView;

@DisplayName("Client formatting: countdowns and status pills")
class UiFormatTest {

	@ParameterizedTest(name = "{0} seconds is shown as {1}")
	@CsvSource({ "0, 00:00", "9, 00:09", "75, 01:15", "3599, 59:59", "3600, 1h 00m", "3725, 1h 02m",
			"86400, 1d 00h", "200000, 2d 07h" })
	void countdown(long seconds, String expected) {
		assertEquals(expected, UiFormat.countdown(seconds));
	}

	@Test
	@DisplayName("time left never goes below zero")
	void secondsLeftNeverNegative() {
		AuctionView v = new AuctionView();
		v.endsAtMillis = System.currentTimeMillis() - 60_000;
		assertEquals(0, UiFormat.secondsLeft(v, 0));
	}

	@Test
	@DisplayName("the server clock offset is applied")
	void secondsLeftUsesServerClock() {
		AuctionView v = new AuctionView();
		v.endsAtMillis = System.currentTimeMillis() + 100_000;
		// The server clock is 40 seconds ahead of ours, so only about 60 seconds are left.
		long left = UiFormat.secondsLeft(v, 40_000);
		assertEquals(60, left, 1);
	}

	@ParameterizedTest(name = "{0} with {1}s left and winner \"{2}\" shows {3}")
	@CsvSource({ "OPEN, 300, , LIVE, pill-live", "OPEN, 30, , ENDING SOON, pill-ending", "OPEN, 0, , CLOSING, pill-ending",
			"CLOSED, 0, bob, SOLD, pill-sold", "CLOSED, 0, , NOT SOLD, pill-neutral",
			"CANCELLED, 0, , CANCELLED, pill-neutral" })
	void statusPill(String status, long left, String winner, String text, String style) {
		AuctionView v = new AuctionView();
		v.status = status;
		v.winner = winner;
		assertArrayEquals(new String[] { text, style }, UiFormat.statusPill(v, left));
	}
}
