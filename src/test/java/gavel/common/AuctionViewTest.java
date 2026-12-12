package gavel.common;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("AuctionView: minimum next bid")
class AuctionViewTest {

	@Test
	@DisplayName("with no bids, the minimum is the start price")
	void noBidsMeansStartPrice() {
		AuctionView v = new AuctionView();
		v.startPriceCents = 1000;
		v.minIncrementCents = 100;
		assertEquals(1000, v.minimumBidCents());
	}

	@Test
	@DisplayName("after a bid, the minimum is the price plus one step")
	void afterBidIsPricePlusStep() {
		AuctionView v = new AuctionView();
		v.startPriceCents = 1000;
		v.minIncrementCents = 250;
		v.currentPriceCents = 4000L;
		assertEquals(4250, v.minimumBidCents());
	}

	@Test
	@DisplayName("a view survives the JSON round trip used by the REST API and live events")
	void jsonRoundTrip() throws Exception {
		AuctionView v = new AuctionView();
		v.id = 7;
		v.title = "Lamp";
		v.currentPriceCents = 1234L;
		v.leader = "bob";
		String json = Json.MAPPER.writeValueAsString(v);
		assertFalse(json.contains("minimumBidCents"), "helper methods must not become JSON fields");
		AuctionView back = Json.MAPPER.readValue(json, AuctionView.class);
		assertEquals(7, back.id);
		assertEquals("Lamp", back.title);
		assertEquals(1234L, back.currentPriceCents);
		assertEquals("bob", back.leader);
	}
}
