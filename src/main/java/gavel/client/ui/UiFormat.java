package gavel.client.ui;

import gavel.common.AuctionView;

/**
 * Small, pure helper functions for the screens: countdown text and status pills.
 *
 * <p>"Pure" means the result depends only on the arguments (no UI, no network), which is why
 * they live in their own class: they are easy to unit test (see UiFormatTest) without starting
 * JavaFX at all.
 */
final class UiFormat {

	private UiFormat() {
	}

	/**
	 * Seconds left on an auction, according to the SERVER's clock.
	 *
	 * <p>The user's computer clock may be off by a few seconds. Each AuctionView carries the
	 * server's time when it was made, so the app keeps {@code clockOffsetMillis = server - local}
	 * and adds it to the local time. That way every user sees the same countdown.
	 */
	static long secondsLeft(AuctionView v, long clockOffsetMillis) {
		long now = System.currentTimeMillis() + clockOffsetMillis;
		return Math.max(0, (v.endsAtMillis - now) / 1000);
	}

	/** Countdown text: 75 gives "01:15", 4000 gives "1h 06m", 200000 gives "2d 07h". */
	static String countdown(long seconds) {
		if (seconds >= 86400) {
			return String.format("%dd %02dh", seconds / 86400, (seconds % 86400) / 3600);
		}
		if (seconds >= 3600) {
			return String.format("%dh %02dm", seconds / 3600, (seconds % 3600) / 60);
		}
		return String.format("%02d:%02d", seconds / 60, seconds % 60);
	}

	/**
	 * The coloured status label for an auction: its text and the CSS class that colours it.
	 * Returns a two-element array {text, styleClass}.
	 */
	static String[] statusPill(AuctionView v, long secondsLeft) {
		switch (v.status) {
		case "CLOSED":
			return v.winner == null ? new String[] { "NOT SOLD", "pill-neutral" } : new String[] { "SOLD", "pill-sold" };
		case "CANCELLED":
			return new String[] { "CANCELLED", "pill-neutral" };
		default:
			if (secondsLeft == 0) {
				return new String[] { "CLOSING", "pill-ending" };
			}
			return secondsLeft < 60 ? new String[] { "ENDING SOON", "pill-ending" } : new String[] { "LIVE", "pill-live" };
		}
	}

	/** True while the auction is OPEN. */
	static boolean isOpen(AuctionView v) {
		return "OPEN".equals(v.status);
	}
}
