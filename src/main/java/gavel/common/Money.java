package gavel.common;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Helpers for money.
 *
 * <p><b>Rule used everywhere in Gavel:</b> money is a {@code long} number of whole cents
 * ($12.50 is stored as 1250). We never use {@code double} for money, because binary
 * floating point cannot represent most decimal fractions exactly (0.1 + 0.2 is not 0.3),
 * and those tiny errors add up when you add and subtract balances thousands of times.
 * Whole cents in a {@code long} add and subtract exactly, and MySQL stores them in
 * a {@code BIGINT} column, so Java and the database agree to the cent.
 *
 * <p>This class only converts between cents and the text a person types or reads.
 * It has a private constructor and only static methods: it is a utility class, not
 * something you create objects of.
 */
public final class Money {

	private Money() {
	}

	/**
	 * Formats cents for display: 123456 becomes "$1,234.56", -250 becomes "-$2.50".
	 *
	 * <p>A new {@link DecimalFormat} is created on every call on purpose. DecimalFormat keeps
	 * internal state while it formats and is <b>not thread-safe</b>; Gavel formats money from
	 * many threads at once (server threads, UI thread), so sharing one instance in a static
	 * field could garble output. Creating one is cheap compared to everything else we do.
	 *
	 * @param cents amount in cents (may be negative)
	 * @return the amount as dollars with a thousands separator and exactly two decimals
	 */
	public static String format(long cents) {
		DecimalFormat f = new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US));
		// BigDecimal.valueOf(1234, 2) means 1234 x 10^-2 = 12.34, an exact decimal value.
		String s = f.format(BigDecimal.valueOf(Math.abs(cents), 2));
		return (cents < 0 ? "-$" : "$") + s;
	}

	/**
	 * Parses what a user typed ("12", "12.5", "$1,012.50") into cents.
	 *
	 * <p>BigDecimal is used because it parses decimal text exactly. We refuse more than two
	 * decimal places (12.345) instead of silently rounding, because silently changing an
	 * amount someone typed is worse than asking them to fix it.
	 *
	 * @param text the amount as typed by a person
	 * @return the amount in cents
	 * @throws IllegalArgumentException if the text is not a valid amount
	 */
	public static long parseDollars(String text) {
		try {
			BigDecimal d = new BigDecimal(text.trim().replace("$", "").replace(",", ""));
			if (d.scale() > 2) {
				throw new IllegalArgumentException("Use at most 2 decimal places");
			}
			// setScale(2, UNNECESSARY) turns 12.5 into 12.50 and would throw if rounding were needed.
			// movePointRight(2) turns 12.50 into 1250. longValueExact() throws if it does not fit in a long.
			return d.setScale(2, RoundingMode.UNNECESSARY).movePointRight(2).longValueExact();
		} catch (NumberFormatException | ArithmeticException e) {
			throw new IllegalArgumentException("Not a valid amount: " + text);
		}
	}
}
