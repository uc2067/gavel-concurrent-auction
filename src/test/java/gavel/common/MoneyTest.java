package gavel.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

@DisplayName("Money: cents <-> dollars")
class MoneyTest {

	@ParameterizedTest(name = "{0} cents is shown as {1}")
	@CsvSource({ "0, $0.00", "5, $0.05", "1250, $12.50", "123456, '$1,234.56'", "100000000, '$1,000,000.00'",
			"-250, -$2.50" })
	void formats(long cents, String expected) {
		assertEquals(expected, Money.format(cents));
	}

	@ParameterizedTest(name = "\"{0}\" is {1} cents")
	@CsvSource({ "12, 1200", "12.5, 1250", "12.50, 1250", "0.01, 1", "'$1,234.56', 123456", "' 7 ', 700" })
	void parses(String text, long expectedCents) {
		assertEquals(expectedCents, Money.parseDollars(text));
	}

	@ParameterizedTest(name = "\"{0}\" is rejected")
	@ValueSource(strings = { "", "abc", "12.345", "1.2.3", "$", "12,5x" })
	void rejectsBadInput(String text) {
		assertThrows(IllegalArgumentException.class, () -> Money.parseDollars(text));
	}

	@ParameterizedTest(name = "{0} cents survives format then parse")
	@ValueSource(longs = { 0, 1, 99, 100, 1050, 123456789 })
	void roundTrips(long cents) {
		assertEquals(cents, Money.parseDollars(Money.format(cents)));
	}
}
