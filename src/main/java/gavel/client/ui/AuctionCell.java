package gavel.client.ui;

import atlantafx.base.controls.Spacer;
import gavel.common.AuctionView;
import gavel.common.Money;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * How one auction looks in the left-hand list: a card with title and status pill, seller and
 * countdown, price, and how it relates to you (YOUR LISTING, WINNING, OUTBID, LOST, YOU WON).
 *
 * <h2>Cell reuse</h2>
 * A JavaFX {@code ListView} does not create one cell per item. It creates only enough cells to
 * fill the visible area and <b>reuses</b> them while you scroll, calling {@link #updateItem}
 * with whichever item a cell should show now (or {@code empty = true} for a blank row). So
 * updateItem must always set every label, and clear the cell when it is empty; otherwise old
 * text from a previous item would show through.
 *
 * <h2>Price flash</h2>
 * The cell remembers which auction and price it showed last time. If it is asked to show the
 * <i>same</i> auction again with a <i>different</i> price, someone just bid, so the card is
 * tinted for a moment (see {@link Motion#highlight}). A different auction in a reused cell is
 * not a bid, so it does not flash.
 */
final class AuctionCell extends ListCell<AuctionView> {

	// What a card needs to know about the logged-in user.
	interface Context {
		String me();

		boolean hasBidOn(long auctionId);

		long clockOffsetMillis();
	}

	private final Context ctx;
	private final Label title = new Label();
	private final Label status = new Label();
	private final Label seller = new Label();
	private final Label countdown = new Label();
	private final Label price = new Label();
	private final Label leader = new Label();
	private final Label relation = new Label();
	private final VBox card;
	private long shownId = -1;     // which auction this cell showed last time
	private Long shownPrice;        // and at what price

	AuctionCell(Context ctx) {
		this.ctx = ctx;
		title.getStyleClass().add("card-title");
		title.setMaxWidth(260);
		status.getStyleClass().add("pill");
		seller.getStyleClass().add("card-meta");
		countdown.getStyleClass().add("countdown");
		price.getStyleClass().add("card-price");
		leader.getStyleClass().add("card-meta");
		relation.getStyleClass().add("pill");

		HBox row1 = new HBox(8, title, new Spacer(), status);
		HBox row2 = new HBox(8, seller, new Spacer(), countdown);
		HBox row3 = new HBox(8, price, leader, new Spacer(), relation);
		row1.setStyle("-fx-alignment: center-left;");
		row3.setStyle("-fx-alignment: baseline-left;");
		card = new VBox(row1, row2, row3);
		card.getStyleClass().add("auction-card");
		setText(null);
		setPrefWidth(0);   // let the card follow the list's width (no sideways scrolling)
	}

	@Override
	/** Fills this reused cell for item {@code v} (or clears it if {@code empty}). See class comment. */
	protected void updateItem(AuctionView v, boolean empty) {
		super.updateItem(v, empty);
		if (empty || v == null) {
			setGraphic(null);
			shownId = -1;
			return;
		}
		if (v.id == shownId && v.currentPriceCents != null && !v.currentPriceCents.equals(shownPrice)) {
			Motion.highlight(card, "flash", Duration.millis(900));
		}
		shownId = v.id;
		shownPrice = v.currentPriceCents;
		long left = UiFormat.secondsLeft(v, ctx.clockOffsetMillis());
		boolean open = UiFormat.isOpen(v);

		title.setText(v.title);
		String[] pill = UiFormat.statusPill(v, left);
		status.setText(pill[0]);
		status.getStyleClass().setAll("label", "pill", pill[1]);

		seller.setText("by " + v.seller);
		countdown.setText(open ? UiFormat.countdown(left) + " left" : "");
		countdown.getStyleClass().setAll("label", "countdown");
		if (open && left < 60) {
			countdown.getStyleClass().add("urgent");
		}

		if (v.currentPriceCents == null) {
			price.setText(Money.format(v.startPriceCents));
			leader.setText(open ? "starting bid" : "no bids");
		} else {
			price.setText(Money.format(v.currentPriceCents));
			String who = open ? v.leader : (v.winner != null ? v.winner : v.leader);
			leader.setText(who == null ? "" : (open ? "leader " : "won by ") + who);
		}

		String me = ctx.me();
		String[] rel = null;
		if (me.equals(v.seller)) {
			rel = new String[] { "YOUR LISTING", "pill-mine" };
		} else if (me.equals(v.winner)) {
			rel = new String[] { "YOU WON", "pill-winning" };
		} else if (open && me.equals(v.leader)) {
			rel = new String[] { "WINNING", "pill-winning" };
		} else if (ctx.hasBidOn(v.id) && (open || v.winner != null)) {
			rel = new String[] { open ? "OUTBID" : "LOST", "pill-outbid" };
		}
		relation.setVisible(rel != null);
		relation.setManaged(rel != null);
		if (rel != null) {
			relation.setText(rel[0]);
			relation.getStyleClass().setAll("label", "pill", rel[1]);
		}
		setGraphic(card);
	}
}
