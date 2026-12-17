package gavel.client.ui;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import atlantafx.base.controls.Spacer;
import atlantafx.base.theme.Styles;
import gavel.client.GavelApi;
import gavel.common.AuctionView;
import gavel.common.Money;
import gavel.common.api.ApiTypes.NewAuctionRequest;
import gavel.common.WalletView;
import javafx.animation.FadeTransition;
import javafx.animation.KeyFrame;
import javafx.animation.ParallelTransition;
import javafx.animation.PauseTransition;
import javafx.animation.SequentialTransition;
import javafx.animation.Timeline;
import javafx.animation.TranslateTransition;
import javafx.application.Platform;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.ColumnConstraints;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.shape.Circle;
import javafx.util.Duration;

/**
 * The main screen after login.
 *
 * <h2>Layout</h2>
 * <pre>
 *  +------------------------------------------------------------------------+
 *  | app bar: Gavel | Balance | In escrow | Add funds | + New listing | user |
 *  +----------------------+------------------------------+------------------+
 *  | auction list         | detail of the selected one:  | live activity    |
 *  | (search, filters,    | status, countdown, price,    | feed (last 40    |
 *  |  one card per item)  | bid box with quick buttons   |  events)         |
 *  +----------------------+------------------------------+------------------+
 *  | status bar: connection dot, server address                             |
 *  +------------------------------------------------------------------------+
 * </pre>
 *
 * <h2>Threads</h2>
 * Everything in this class runs on the JavaFX Application Thread. Server events arrive on the
 * WebSocket listener thread (inside GavelApi), so {@link #wireConnection} wraps each one in
 * {@code Platform.runLater(...)}, which queues the code to run on the UI thread. Because only one
 * thread ever touches these fields, plain HashMap/HashSet are fine here (no locks needed).
 *
 * <h2>Keeping the screen correct</h2>
 * {@code auctions} holds the newest known version of every auction. {@link #applyAuction}
 * ignores any view whose version is lower than the one already held, so an old message that
 * arrives late can never move a price backwards on screen.
 *
 * <h2>Feedback and motion</h2>
 * Small animations from {@link Motion} make live changes easy to notice: the price box pulses
 * when someone bids, the wallet chips flash when money moves, the bid button turns green when a
 * bid is accepted, the input shakes when it is rejected, and new feed rows slide in. They are
 * visual only and never change any data.
 *
 * <h2>Countdown</h2>
 * A {@link Timeline} ticks every second and redraws only the timers; it does not ask the server
 * anything. The end times come from the server, corrected by the server-minus-local clock offset.
 */
final class MainView implements AuctionCell.Context {

	private static final Logger log = LoggerFactory.getLogger(MainView.class);
	private static final DateTimeFormatter CLOCK = DateTimeFormatter.ofPattern("HH:mm:ss");
	private static final int FEED_LIMIT = 40;
	/** Narrower than this (in px), the screen switches to the compact, stacked layout. */
	private static final double COMPACT_BELOW = 900;

	private enum Filter { ALL, LIVE, SELLING, WINNING }

	private final GavelApp app;
	private final GavelApi conn;
	private final WalletView wallet;
	private final String host;
	private final int port;
	private final String me;
	private final boolean admin;

	// Latest known state of each auction. An event older than what we have (lower version) is ignored.
	private final Map<Long, AuctionView> auctions = new HashMap<>();
	private final ObservableList<AuctionView> items = FXCollections.observableArrayList();
	private final Set<Long> bidOn = new HashSet<>();
	private long clockOffsetMillis;
	private Long selectedId;
	private boolean rebuilding;
	private boolean loggingOut;
	private boolean bidInFlight;   // true while a bid request is waiting for the server
	private Filter filter = Filter.ALL;

	private final StackPane root;
	private final Timeline ticker;

	// Responsive layout: the same panels are placed side by side (wide) or stacked (compact).
	private final BorderPane frame = new BorderPane();
	private final VBox appBarBox = new VBox();
	private Node brand;
	private Label subtitle;
	private Button addFundsButton;
	private Button newListingButton;
	private Node themeSwitch;
	private MenuButton userMenu;
	private VBox listPanel;
	private VBox detailPanel;
	private VBox activityPanel;
	private Boolean compact;   // null until the first layout pass

	// App bar
	private final Label balanceValue = new Label();
	private final Label escrowValue = new Label();
	private Node balanceChip;
	private Node escrowChip;
	private final VBox banner = new VBox();

	// List
	private final ListView<AuctionView> list = new ListView<>(items);
	private final TextField search = new TextField();
	private final Label count = new Label();

	// Detail
	private final VBox detailContent = new VBox(14);
	private final VBox detailEmpty = new VBox();
	private final Label detailStatus = new Label();
	private final Label detailTimer = new Label();
	private final Label detailTitle = new Label();
	private final Label detailSeller = new Label();
	private final Label statPrice = new Label();
	private final Label statPriceLabel = new Label();
	private final Label statLeader = new Label();
	private final Label statMinimum = new Label();
	private final Label statReserve = new Label();
	private final VBox bidBox = new VBox();
	private final Label sellerNote = new Label();
	private final TextField bidField = new TextField();
	private final Button bidButton = new Button("Place bid");
	private final Label bidMessage = new Label();
	private final Button cancelButton = new Button("Cancel this auction");

	// Activity, status bar and toast
	private final VBox feed = new VBox();
	private final Label feedEmpty = new Label("Bids, new listings and results appear here as they happen.");
	private final Region connDot = new Region();
	private final Label connText = new Label();
	private final HBox toast = new HBox();
	private final Label toastText = new Label();
	private SequentialTransition toastAnim;

	MainView(GavelApp app, GavelApi conn, WalletView wallet, String host, int port) {
		this.app = app;
		this.conn = conn;
		this.wallet = wallet;
		this.host = host;
		this.port = port;
		this.me = wallet.username;
		this.admin = "ADMIN".equals(wallet.role);

		buildAppBar();
		listPanel = listPanel();
		buildRightPanels();
		frame.setTop(new VBox(appBarBox, banner));
		frame.setBottom(statusBar());

		toast.getStyleClass().add("toast");
		toast.getChildren().add(toastText);
		toast.setMaxSize(Region.USE_PREF_SIZE, Region.USE_PREF_SIZE);
		toast.setOpacity(0);
		toast.setMouseTransparent(true);
		StackPane.setAlignment(toast, Pos.BOTTOM_CENTER);
		StackPane.setMargin(toast, new Insets(0, 0, 56, 0));
		root = new StackPane(frame, toast);
		applyLayout(false);
		// Switch layout when the window crosses COMPACT_BELOW, e.g. when tiled to half the screen.
		root.widthProperty().addListener((o, a, w) -> {
			if (w.doubleValue() > 0) {
				applyLayout(w.doubleValue() < COMPACT_BELOW);
			}
		});

		banner.getStyleClass().add("banner");
		banner.getChildren().add(new Label("Disconnected from the server. Log out and log in again once it is running."));
		show(banner, false);

		applyWallet(wallet);
		wireConnection();
		refreshDetail();

		ticker = new Timeline(new KeyFrame(Duration.seconds(1), e -> {
			list.refresh();
			refreshTimer();
		}));
		ticker.setCycleCount(Timeline.INDEFINITE);
		ticker.play();
		loadAuctions();
	}

	Parent root() {
		return root;
	}

	void shutdown() {
		loggingOut = true;
		ticker.stop();
		conn.close();
	}

	// ---------- AuctionCell.Context ----------

	@Override
	public String me() {
		return me;
	}

	@Override
	public boolean hasBidOn(long auctionId) {
		return bidOn.contains(auctionId);
	}

	@Override
	public long clockOffsetMillis() {
		return clockOffsetMillis;
	}

	// ---------- Layout ----------

	private void buildAppBar() {
		Label word = new Label("Gavel");
		word.getStyleClass().add("wordmark");
		Circle dot = new Circle(4);
		dot.getStyleClass().add("wordmark-dot");
		HBox brandBox = new HBox(5, word, dot);
		brandBox.setAlignment(Pos.BASELINE_LEFT);
		brand = brandBox;
		subtitle = new Label("Live auction house");
		subtitle.getStyleClass().add("muted");
		HBox.setMargin(subtitle, new Insets(4, 0, 0, 6));

		Button addFunds = new Button("Add funds");
		addFunds.getStyleClass().add(Styles.BUTTON_OUTLINED);
		addFunds.setOnAction(e -> addFundsDialog());
		Button newListing = new Button("+  New listing");
		newListing.getStyleClass().add(Styles.ACCENT);
		newListing.setId("newListing");
		newListing.setOnAction(e -> newListingDialog());

		Label avatar = new Label(me.substring(0, 1).toUpperCase(Locale.ROOT));
		avatar.getStyleClass().add("avatar");
		MenuButton user = new MenuButton(me + (admin ? "  (admin)" : ""), avatar);
		user.getStyleClass().add(Styles.FLAT);
		MenuItem logout = new MenuItem("Log out");
		logout.setOnAction(e -> {
			log.info("{} logged out", me);
			app.showLogin(host, String.valueOf(port));
		});
		if (admin) {
			MenuItem suspend = new MenuItem("Suspend or reinstate a user...");
			suspend.setOnAction(e -> suspendDialog());
			MenuItem check = new MenuItem("Check correctness (invariants)");
			check.setOnAction(e -> checkInvariants());
			user.getItems().addAll(suspend, check, new SeparatorMenuItem());
		}
		user.getItems().add(logout);

		balanceChip = chip("BALANCE", balanceValue, "chip-balance");
		escrowChip = chip("IN ESCROW", escrowValue, "chip-escrow");
		addFundsButton = addFunds;
		newListingButton = newListing;
		themeSwitch = app.themeSwitch();
		userMenu = user;
		appBarBox.getStyleClass().add("app-bar");
	}

	/**
	 * Places the app bar items and the three panels for a wide or a compact window. The nodes are
	 * built once and only moved between containers, so their state (selection, typed bid,
	 * feed rows, animations) is kept when the layout switches.
	 */
	private void applyLayout(boolean makeCompact) {
		if (compact != null && compact == makeCompact) {
			return;
		}
		compact = makeCompact;
		if (makeCompact) {
			root.getStyleClass().add("compact");
		} else {
			root.getStyleClass().remove("compact");
		}

		// App bar: one row when wide; two rows when compact (actions, then money and theme).
		if (makeCompact) {
			appBarBox.getChildren().setAll(
					barRow(brand, new Spacer(), addFundsButton, newListingButton, userMenu),
					barRow(balanceChip, escrowChip, new Spacer(), themeSwitch));
		} else {
			appBarBox.getChildren().setAll(barRow(brand, subtitle, new Spacer(), balanceChip, escrowChip,
					addFundsButton, newListingButton, themeSwitch, userMenu));
		}

		// Workspace: list | (detail over activity) when wide; one scrolling column when compact.
		if (makeCompact) {
			listPanel.setMinWidth(0);
			listPanel.setPrefHeight(250);
			listPanel.setMinHeight(220);
			activityPanel.setPrefHeight(240);
			VBox stack = new VBox(listPanel, detailPanel, activityPanel);
			stack.getStyleClass().add("workspace");
			ScrollPane scroll = new ScrollPane(stack);
			scroll.setFitToWidth(true);
			scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
			scroll.getStyleClass().add("workspace-scroll");
			frame.setCenter(scroll);
		} else {
			listPanel.setMinWidth(380);
			listPanel.setPrefHeight(Region.USE_COMPUTED_SIZE);
			listPanel.setMinHeight(Region.USE_COMPUTED_SIZE);
			activityPanel.setPrefHeight(Region.USE_COMPUTED_SIZE);
			VBox col = new VBox(16, detailPanel, activityPanel);
			HBox.setHgrow(col, Priority.ALWAYS);
			HBox ws = new HBox(listPanel, col);
			ws.getStyleClass().add("workspace");
			frame.setCenter(ws);
		}
	}

	private static HBox barRow(Node... nodes) {
		HBox row = new HBox(nodes);
		row.getStyleClass().add("app-bar-row");
		return row;
	}

	private static Node chip(String label, Label value, String style) {
		Label l = new Label(label);
		l.getStyleClass().add("chip-label");
		value.getStyleClass().add("chip-value");
		HBox chip = new HBox(l, value);
		chip.getStyleClass().addAll("chip", style);
		return chip;
	}

	private VBox listPanel() {
		Label title = new Label("Auctions");
		title.getStyleClass().add("panel-title");
		count.getStyleClass().add("count-badge");
		HBox header = new HBox(8, title, count);
		header.setAlignment(Pos.CENTER_LEFT);

		search.setPromptText("Search items");
		search.textProperty().addListener((o, a, b) -> rebuildList());

		ToggleGroup group = new ToggleGroup();
		HBox filters = new HBox();
		Filter[] values = Filter.values();
		String[] names = { "All", "Live", "Selling", "Winning" };
		for (int i = 0; i < values.length; i++) {
			Filter f = values[i];
			ToggleButton b = new ToggleButton(names[i]);
			b.setToggleGroup(group);
			b.getStyleClass().add(i == 0 ? Styles.LEFT_PILL : i == values.length - 1 ? Styles.RIGHT_PILL : Styles.CENTER_PILL);
			b.setMaxWidth(Double.MAX_VALUE);
			HBox.setHgrow(b, Priority.ALWAYS);
			b.setOnAction(e -> {
				if (!b.isSelected()) {
					b.setSelected(true);
				}
				filter = f;
				rebuildList();
			});
			b.setSelected(i == 0);
			filters.getChildren().add(b);
		}

		list.getStyleClass().add("auction-list");
		list.setCellFactory(lv -> new AuctionCell(this));
		list.setPlaceholder(emptyState("No auctions here yet", "List an item with  + New listing  to start one."));
		list.getSelectionModel().selectedItemProperty().addListener((o, old, v) -> {
			if (rebuilding || v == null) {
				return;
			}
			boolean changed = selectedId == null || selectedId != v.id;
			selectedId = v.id;
			if (changed) {
				bidMessage.setText("");
				bidField.setText(dollars(v.minimumBidCents()));
			}
			refreshDetail();
			if (changed) {
				Motion.fadeIn(detailContent, 6);   // soft hand-over to the newly picked auction
			}
		});
		VBox.setVgrow(list, Priority.ALWAYS);

		VBox panel = new VBox(header, search, filters, list);
		panel.getStyleClass().add("panel");
		panel.setPrefWidth(440);
		panel.setMinWidth(380);
		return panel;
	}

	private void buildRightPanels() {
		VBox detail = new VBox(new StackPane(detailContent, detailEmpty));
		detail.getStyleClass().add("panel");
		buildDetail();

		Label feedTitle = new Label("Live activity");
		feedTitle.getStyleClass().add("panel-title");
		feedEmpty.getStyleClass().add("muted");
		feedEmpty.setWrapText(true);
		feed.getChildren().add(feedEmpty);
		ScrollPane feedScroll = new ScrollPane(feed);
		feedScroll.setFitToWidth(true);
		feedScroll.setStyle("-fx-background-color: transparent; -fx-background: transparent;");
		VBox.setVgrow(feedScroll, Priority.ALWAYS);
		VBox activity = new VBox(feedTitle, feedScroll);
		activity.getStyleClass().add("panel");
		activity.setMinHeight(150);
		VBox.setVgrow(activity, Priority.ALWAYS);

		detailPanel = detail;
		activityPanel = activity;
	}

	private void buildDetail() {
		detailStatus.getStyleClass().add("pill");
		detailTimer.getStyleClass().add("big-timer");
		Label endsIn = new Label("ends in");
		endsIn.getStyleClass().add("muted");
		HBox top = new HBox(10, detailStatus, new Spacer(), endsIn, detailTimer);
		top.setAlignment(Pos.CENTER_LEFT);

		detailTitle.getStyleClass().add("detail-title");
		detailSeller.getStyleClass().add("muted");

		statPrice.getStyleClass().addAll("stat-value", "price");
		GridPane stats = new GridPane();
		stats.setHgap(10);
		stats.setVgap(10);
		ColumnConstraints half = new ColumnConstraints();
		half.setPercentWidth(50);
		stats.getColumnConstraints().addAll(half, half);
		stats.add(stat(statPriceLabel, statPrice), 0, 0);
		stats.add(stat(new Label("LEADER"), statLeader), 1, 0);
		stats.add(stat(new Label("NEXT MINIMUM BID"), statMinimum), 0, 1);
		stats.add(stat(new Label("RESERVE"), statReserve), 1, 1);
		statPriceLabel.setText("CURRENT BID");

		Label bidLabel = new Label("YOUR BID");
		bidLabel.getStyleClass().add("field-label");
		Label dollar = new Label("$");
		dollar.getStyleClass().add("dollar");
		bidField.getStyleClass().add("bid-field");
		bidField.setId("bidField");
		bidField.setOnAction(e -> placeBid());
		// Keep the button label in step with the amount typed, e.g. "Bid $12.00".
		bidField.textProperty().addListener((o, a, b) -> updateBidButtonText());
		HBox.setHgrow(bidField, Priority.ALWAYS);
		HBox input = new HBox(8, dollar, bidField);
		input.setAlignment(Pos.CENTER_LEFT);

		HBox quick = new HBox(8, quickButton("Minimum", 0), quickButton("+ $1", 100), quickButton("+ $5", 500),
				quickButton("+ $10", 1000), quickButton("+ $25", 2500));
		bidButton.getStyleClass().addAll(Styles.ACCENT, "bid-button");
		bidButton.setId("bidButton");
		bidButton.setMaxWidth(Double.MAX_VALUE);
		bidButton.setOnAction(e -> placeBid());
		bidMessage.getStyleClass().add("form-message");
		bidMessage.setWrapText(true);
		bidMessage.managedProperty().bind(bidMessage.textProperty().isNotEmpty());
		bidMessage.visibleProperty().bind(bidMessage.textProperty().isNotEmpty());
		bidBox.getChildren().addAll(bidLabel, input, quick, bidButton, bidMessage);
		bidBox.getStyleClass().add("bid-box");

		sellerNote.getStyleClass().add("muted");
		sellerNote.setWrapText(true);

		cancelButton.getStyleClass().addAll(Styles.DANGER, Styles.BUTTON_OUTLINED);
		cancelButton.setOnAction(e -> cancelSelected());

		detailContent.getChildren().addAll(top, new VBox(2, detailTitle, detailSeller), stats, bidBox, sellerNote,
				cancelButton);

		Node empty = emptyState("Pick an auction", "Select an item on the left to see its details and bid.");
		detailEmpty.getChildren().add(empty);
		detailEmpty.setAlignment(Pos.CENTER);
		detailEmpty.setMinHeight(300);
	}

	private Button quickButton(String text, long addCents) {
		Button b = new Button(text);
		b.getStyleClass().addAll(Styles.SMALL, Styles.ROUNDED, "quick-bid");
		b.setOnAction(e -> {
			AuctionView v = selected();
			if (v == null) {
				return;
			}
			long base;
			if (addCents == 0) {
				base = v.minimumBidCents();
			} else {
				try {
					base = Math.max(Money.parseDollars(bidField.getText()), v.minimumBidCents()) + addCents;
				} catch (IllegalArgumentException ex) {
					base = v.minimumBidCents() + addCents;
				}
			}
			bidField.setText(dollars(base));
		});
		return b;
	}

	private static VBox stat(Label label, Label value) {
		label.getStyleClass().add("stat-label");
		if (!value.getStyleClass().contains("stat-value")) {
			value.getStyleClass().add("stat-value");
		}
		VBox box = new VBox(label, value);
		box.getStyleClass().add("stat");
		return box;
	}

	private static Node emptyState(String title, String text) {
		Label t = new Label(title);
		t.getStyleClass().add("empty-title");
		Label s = new Label(text);
		s.getStyleClass().add("muted");
		s.setWrapText(true);
		VBox box = new VBox(t, s);
		box.getStyleClass().add("empty-state");
		box.setMaxWidth(320);
		return box;
	}

	private Node statusBar() {
		connDot.getStyleClass().add("conn-dot");
		connText.setText("Connected to " + host + ":" + port);
		connText.getStyleClass().add("muted");
		Label hint = new Label("Prices and timers update live");
		hint.getStyleClass().add("muted");
		HBox bar = new HBox(connDot, connText, new Spacer(), hint);
		bar.getStyleClass().add("status-bar");
		return bar;
	}

	// ---------- Server events ----------

	/** Connects server events to the screen. Each callback hops to the UI thread with runLater. */
	private void wireConnection() {
		conn.onAuctionEvent(v -> Platform.runLater(() -> applyAuction(v, true)));
		conn.onWalletEvent(w -> Platform.runLater(() -> applyWallet(w)));
		conn.onDisconnect(() -> Platform.runLater(() -> {
			if (loggingOut) {
				return;
			}
			show(banner, true);
			connDot.getStyleClass().setAll("conn-dot", "down");
			connText.setText("Disconnected from " + host + ":" + port);
			bidButton.setDisable(true);
		}));
	}

	/** Asks for the full list once after login; later changes arrive as live events. */
	private void loadAuctions() {
		conn.listAuctions().whenComplete((all, err) -> Platform.runLater(() -> {
			if (err != null) {
				toast(LoginView.errorText(err), false);
				return;
			}
			for (AuctionView v : all) {
				applyAuction(v, false);
			}
			if (selectedId == null && !items.isEmpty()) {
				list.getSelectionModel().select(0);
			}
		}));
	}

	/**
	 * Merges one auction into the screen: ignores it if it is older than what we have, updates
	 * the clock offset, refreshes the list and the detail panel, and (for live events) writes the
	 * activity feed and personal notifications such as "You were outbid".
	 */
	private void applyAuction(AuctionView v, boolean live) {
		AuctionView old = auctions.get(v.id);
		if (old != null && old.version > v.version) {
			return;   // stale event: never move the screen backwards
		}
		clockOffsetMillis = v.serverNowMillis - System.currentTimeMillis();
		auctions.put(v.id, v);
		if (me.equals(v.leader)) {
			bidOn.add(v.id);
		}
		if (live) {
			announce(old, v);
		}
		boolean priceMoved = old != null && v.currentPriceCents != null
				&& !v.currentPriceCents.equals(old.currentPriceCents);
		if (priceMoved && selectedId != null && selectedId == v.id) {
			Node priceBox = statPrice.getParent();
			Motion.pulse(priceBox);
			Motion.highlight(priceBox, "flash", Duration.millis(900));
		}
		rebuildList();
		if (selectedId != null && selectedId == v.id) {
			try {
				if (UiFormat.isOpen(v) && Money.parseDollars(bidField.getText()) < v.minimumBidCents()) {
					bidField.setText(dollars(v.minimumBidCents()));
				}
			} catch (IllegalArgumentException ex) {
				bidField.setText(dollars(v.minimumBidCents()));
			}
		}
		refreshDetail();
	}

	/** Works out what happened by comparing the old and new view, and tells the user. */
	private void announce(AuctionView old, AuctionView v) {
		if (old == null) {
			if (UiFormat.isOpen(v)) {
				addFeed("listed", "New listing: " + v.title + " by " + v.seller);
			}
			return;
		}
		boolean priceChanged = v.currentPriceCents != null && !v.currentPriceCents.equals(old.currentPriceCents);
		if (priceChanged && UiFormat.isOpen(v)) {
			addFeed("bid", v.leader + " bid " + Money.format(v.currentPriceCents) + " on " + v.title);
			if (me.equals(old.leader) && !me.equals(v.leader)) {
				toast("You were outbid on " + v.title, false);
				if (selectedId != null && selectedId == v.id) {
					Motion.highlight(bidBox, "flash-danger", Duration.millis(1200));
					// Replace the old "You are in the lead" line, which is no longer true.
					bidMessage("You were outbid by " + v.leader + ". The minimum is now "
							+ Money.format(v.minimumBidCents()) + ".", true);
				}
			}
		}
		if (UiFormat.isOpen(old) && !UiFormat.isOpen(v)) {
			if ("CANCELLED".equals(v.status)) {
				addFeed("ended", v.title + " was cancelled");
			} else if (v.winner != null) {
				addFeed("sold", v.title + " sold to " + v.winner + " for " + Money.format(v.currentPriceCents));
				if (me.equals(v.winner)) {
					toast("You won " + v.title + "!", true);
				} else if (me.equals(v.seller)) {
					toast("Your " + v.title + " sold for " + Money.format(v.currentPriceCents), true);
				}
			} else {
				addFeed("ended", v.title + " ended without a sale");
			}
		}
	}

	private void addFeed(String kind, String text) {
		feed.getChildren().remove(feedEmpty);
		Region dot = new Region();
		dot.getStyleClass().addAll("feed-dot", kind);
		Label t = new Label(text);
		t.getStyleClass().add("feed-text");
		t.setWrapText(true);
		HBox.setHgrow(t, Priority.ALWAYS);
		t.setMaxWidth(Double.MAX_VALUE);
		Label time = new Label(LocalTime.now().format(CLOCK));
		time.getStyleClass().add("feed-time");
		HBox row = new HBox(dot, t, time);
		row.getStyleClass().add("feed-row");
		feed.getChildren().add(0, row);
		Motion.fadeIn(row, -6);   // new rows drop in from above
		if (feed.getChildren().size() > FEED_LIMIT) {
			feed.getChildren().remove(FEED_LIMIT);
		}
	}

	/** Shows a new wallet (pushed by the server after any change to this user's money). */
	private void applyWallet(WalletView w) {
		// Flash a chip when its amount changes (but not on the very first fill after login).
		if (balanceChip != null && !balanceValue.getText().isEmpty()) {
			if (w.balanceCents != wallet.balanceCents) {
				Motion.highlight(balanceChip, "flash", Duration.millis(900));
			}
			if (w.heldCents != wallet.heldCents) {
				Motion.highlight(escrowChip, "flash", Duration.millis(900));
			}
		}
		wallet.balanceCents = w.balanceCents;
		wallet.heldCents = w.heldCents;
		balanceValue.setText(Money.format(w.balanceCents));
		escrowValue.setText(Money.format(w.heldCents));
	}

	// ---------- List ----------

	/** Re-filters and re-sorts the list, keeping the same auction selected. */
	private void rebuildList() {
		String q = search.getText() == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
		List<AuctionView> shown = new ArrayList<>();
		for (AuctionView v : auctions.values()) {
			if (matches(v, q)) {
				shown.add(v);
			}
		}
		shown.sort(ORDER);
		rebuilding = true;
		try {
			items.setAll(shown);
			if (selectedId != null) {
				for (int i = 0; i < items.size(); i++) {
					if (items.get(i).id == selectedId) {
						list.getSelectionModel().select(i);
						break;
					}
				}
			}
		} finally {
			rebuilding = false;
		}
		long live = auctions.values().stream().filter(UiFormat::isOpen).count();
		count.setText(live + " live");
	}

	private boolean matches(AuctionView v, String q) {
		if (!q.isEmpty() && !v.title.toLowerCase(Locale.ROOT).contains(q)) {
			return false;
		}
		switch (filter) {
		case LIVE:
			return UiFormat.isOpen(v);
		case SELLING:
			return me.equals(v.seller);
		case WINNING:
			return (UiFormat.isOpen(v) && me.equals(v.leader)) || me.equals(v.winner);
		default:
			return true;
		}
	}

	// Open auctions first, ending soonest at the top; then finished ones, most recent first.
	private static final Comparator<AuctionView> ORDER = (a, b) -> {
		boolean ao = UiFormat.isOpen(a);
		boolean bo = UiFormat.isOpen(b);
		if (ao != bo) {
			return ao ? -1 : 1;
		}
		return ao ? Long.compare(a.endsAtMillis, b.endsAtMillis) : Long.compare(b.endsAtMillis, a.endsAtMillis);
	};

	// ---------- Detail ----------

	private AuctionView selected() {
		return selectedId == null ? null : auctions.get(selectedId);
	}

	/** Redraws the middle panel for the selected auction (or an empty state). */
	private void refreshDetail() {
		AuctionView v = selected();
		show(detailContent, v != null);
		show(detailEmpty, v == null);
		if (v == null) {
			return;
		}
		boolean open = UiFormat.isOpen(v);
		boolean mine = me.equals(v.seller);

		detailTitle.setText(v.title);
		detailSeller.setText("Listed by " + (mine ? "you" : v.seller));

		if (v.currentPriceCents == null) {
			statPriceLabel.setText("STARTING BID");
			statPrice.setText(Money.format(v.startPriceCents));
		} else {
			statPriceLabel.setText(open ? "CURRENT BID" : "FINAL PRICE");
			statPrice.setText(Money.format(v.currentPriceCents));
		}
		String leader = open ? v.leader : (v.winner != null ? v.winner : v.leader);
		statLeader.setText(leader == null ? "No bids yet" : me.equals(leader) ? "You" : leader);
		setTone(statLeader, me.equals(leader) ? "good" : null);
		statMinimum.setText(open ? Money.format(v.minimumBidCents()) : "-");
		if (!v.hasReserve) {
			statReserve.setText("None");
			setTone(statReserve, null);
		} else {
			statReserve.setText(v.reserveMet ? "Met" : "Not met yet");
			setTone(statReserve, v.reserveMet ? "good" : "warn");
		}

		show(bidBox, open && !mine);
		bidButton.setDisable(conn.isClosed());
		if (mine) {
			sellerNote.setText(open ? "This is your listing. The winner's money is held in escrow and paid to you "
					+ "automatically when the auction closes." : resultText(v, true));
		} else {
			sellerNote.setText(open ? "" : resultText(v, false));
		}
		show(sellerNote, !sellerNote.getText().isEmpty());
		show(cancelButton, admin && open);
		refreshTimer();
	}

	private String resultText(AuctionView v, boolean mine) {
		if ("CANCELLED".equals(v.status)) {
			return "This auction was cancelled and any bid was refunded.";
		}
		if (v.winner == null) {
			return v.hasReserve && !v.reserveMet ? "Ended without a sale: the reserve price was not met."
					: "Ended without a sale.";
		}
		if (mine) {
			return "Sold to " + v.winner + " for " + Money.format(v.currentPriceCents) + ". The money is in your balance.";
		}
		return me.equals(v.winner) ? "You won this auction for " + Money.format(v.currentPriceCents) + "."
				: "Sold to " + v.winner + " for " + Money.format(v.currentPriceCents) + ".";
	}

	/** Called every second by the ticker: updates countdowns only. */
	private void refreshTimer() {
		AuctionView v = selected();
		if (v == null) {
			return;
		}
		long left = UiFormat.secondsLeft(v, clockOffsetMillis);
		boolean open = UiFormat.isOpen(v);
		String[] pill = UiFormat.statusPill(v, left);
		detailStatus.setText(pill[0]);
		detailStatus.getStyleClass().setAll("label", "pill", pill[1]);
		detailTimer.setText(open ? UiFormat.countdown(left) : "--:--");
		detailTimer.getStyleClass().setAll("label", "big-timer");
		if (open && left < 60) {
			detailTimer.getStyleClass().add("urgent");
		}
	}

	private static void setTone(Label l, String tone) {
		l.getStyleClass().removeAll("good", "warn");
		if (tone != null) {
			l.getStyleClass().add(tone);
		}
	}

	private static void show(Node n, boolean visible) {
		n.setVisible(visible);
		n.setManaged(visible);
	}

	// ---------- Actions ----------

	/**
	 * Sends a bid. A fresh random clientBidId (UUID) is attached, so if the request were ever
	 * sent twice the server would apply it only once. The button is disabled until the answer
	 * arrives. The new price itself is shown when the server's AUCTION_EVENT arrives, the same
	 * way every other user sees it.
	 */
	private void placeBid() {
		AuctionView v = selected();
		if (v == null) {
			return;
		}
		long cents;
		try {
			cents = Money.parseDollars(bidField.getText());
		} catch (IllegalArgumentException ex) {
			bidMessage(ex.getMessage(), true);
			return;
		}
		bidInFlight = true;
		bidButton.setDisable(true);
		bidButton.setText("Placing bid...");
		bidMessage("Placing your bid...", false);
		long auctionId = v.id;
		// GavelApi attaches a new random clientBidId (UUID) to the request, which makes a retry safe.
		conn.placeBid(auctionId, cents).whenComplete((data, err) -> Platform.runLater(() -> {
			bidInFlight = false;
			bidButton.setDisable(conn.isClosed());
			if (err != null) {
				updateBidButtonText();
				bidMessage(LoginView.errorText(err), true);
			} else {
				bidOn.add(auctionId);
				bidMessage("Bid of " + Money.format(cents) + " placed. You are in the lead.", false);
				showBidAccepted();
				list.refresh();
			}
		}));
	}

	/** Briefly turns the bid button green with a tick, then puts it back to normal. */
	private void showBidAccepted() {
		bidButton.setText("\u2713  Bid placed");
		bidButton.getStyleClass().remove(Styles.ACCENT);
		bidButton.getStyleClass().add(Styles.SUCCESS);
		Motion.pulse(bidButton);
		PauseTransition back = new PauseTransition(Duration.millis(1400));
		back.setOnFinished(e -> {
			bidButton.getStyleClass().remove(Styles.SUCCESS);
			bidButton.getStyleClass().add(Styles.ACCENT);
			updateBidButtonText();
		});
		back.play();
	}

	/** Shows the amount on the button ("Bid $12.00"), or just "Place bid" if the text is not a price. */
	private void updateBidButtonText() {
		if (bidInFlight || bidButton.getStyleClass().contains(Styles.SUCCESS)) {
			return;   // leave "Placing bid..." or the green tick alone
		}
		try {
			bidButton.setText("Bid " + Money.format(Money.parseDollars(bidField.getText())));
		} catch (IllegalArgumentException ex) {
			bidButton.setText("Place bid");
		}
	}

	private void bidMessage(String text, boolean error) {
		bidMessage.setText(text);
		bidMessage.getStyleClass().setAll("label", "form-message", error ? "error" : "ok");
		Motion.fadeIn(bidMessage, 4);
		if (error) {
			Motion.shake(bidField.getParent());   // shake the "$ [amount]" row
		}
	}

	private void cancelSelected() {
		AuctionView v = selected();
		if (v == null) {
			return;
		}
		conn.cancelAuction(v.id).whenComplete((d, err) -> Platform.runLater(() ->
				toast(err != null ? LoginView.errorText(err) : "Cancelled " + v.title + " and refunded the leader",
						err == null)));
	}

	private <T> Dialog<T> dialog(String title, String header) {
		Dialog<T> d = new Dialog<>();
		d.initOwner(app.stage());
		d.setTitle(title);
		d.setHeaderText(header);
		d.getDialogPane().getStylesheets().add(GavelApp.CSS);
		return d;
	}

	/** Dialog to add play money; the new balance arrives as a WALLET_EVENT. */
	private void addFundsDialog() {
		Dialog<Long> d = dialog("Add funds", "Add play money to your wallet");
		ButtonType add = new ButtonType("Add funds", ButtonBar.ButtonData.OK_DONE);
		d.getDialogPane().getButtonTypes().addAll(add, ButtonType.CANCEL);
		TextField amount = new TextField("100.00");
		HBox quick = new HBox(8);
		for (long dollars : new long[] { 50, 100, 500, 1000 }) {
			Button b = new Button(Money.format(dollars * 100));
			b.getStyleClass().add(Styles.SMALL);
			b.setOnAction(e -> amount.setText(dollars + ".00"));
			quick.getChildren().add(b);
		}
		Label dollar = new Label("$");
		dollar.getStyleClass().add("dollar");
		HBox.setHgrow(amount, Priority.ALWAYS);
		d.getDialogPane().setContent(new VBox(12, quick, new HBox(8, dollar, amount)));
		d.setResultConverter(bt -> {
			if (bt != add) {
				return null;
			}
			try {
				return Money.parseDollars(amount.getText());
			} catch (IllegalArgumentException ex) {
				toast(ex.getMessage(), false);
				return null;
			}
		});
		Platform.runLater(amount::requestFocus);
		d.showAndWait().ifPresent(cents -> {
			conn.deposit(cents).whenComplete((data, err) -> Platform.runLater(() ->
					toast(err != null ? LoginView.errorText(err) : "Added " + Money.format(cents) + " to your wallet",
							err == null)));
		});
	}

	/**
	 * Dialog to list an item. Input is checked before the dialog may close (an event filter on
	 * the OK button consumes the click if something is wrong), and the server checks it again.
	 */
	private void newListingDialog() {
		Dialog<NewAuctionRequest> d = dialog("New listing", "List an item for auction");
		ButtonType list = new ButtonType("List item", ButtonBar.ButtonData.OK_DONE);
		d.getDialogPane().getButtonTypes().addAll(list, ButtonType.CANCEL);

		TextField title = new TextField();
		title.setPromptText("e.g. Vintage camera");
		TextField start = new TextField("10.00");
		TextField reserve = new TextField();
		reserve.setPromptText("Optional");
		TextField step = new TextField("1.00");
		ComboBox<String> duration = new ComboBox<>(FXCollections.observableArrayList(
				"1 minute", "2 minutes", "5 minutes", "15 minutes", "1 hour", "1 day"));
		long[] seconds = { 60, 120, 300, 900, 3600, 86400 };
		duration.getSelectionModel().select(1);
		duration.setMaxWidth(Double.MAX_VALUE);
		Label error = new Label();
		error.getStyleClass().addAll("form-message", "error");

		GridPane g = new GridPane();
		g.setHgap(12);
		g.setVgap(10);
		g.addRow(0, formLabel("ITEM TITLE"), title);
		g.addRow(1, formLabel("STARTING BID ($)"), start);
		g.addRow(2, formLabel("RESERVE PRICE ($)"), reserve);
		g.addRow(3, formLabel("MINIMUM RAISE ($)"), step);
		g.addRow(4, formLabel("DURATION"), duration);
		g.add(error, 0, 5, 2, 1);
		ColumnConstraints c1 = new ColumnConstraints();
		ColumnConstraints c2 = new ColumnConstraints();
		c2.setHgrow(Priority.ALWAYS);
		c2.setMinWidth(240);
		g.getColumnConstraints().addAll(c1, c2);
		d.getDialogPane().setContent(g);

		// Validate before the dialog closes, so a typo keeps the form open with a message.
		Button ok = (Button) d.getDialogPane().lookupButton(list);
		ok.addEventFilter(javafx.event.ActionEvent.ACTION, e -> {
			String problem = null;
			try {
				if (title.getText().isBlank()) {
					problem = "Give the item a title.";
				} else if (Money.parseDollars(start.getText()) <= 0) {
					problem = "The starting bid must be more than $0.";
				} else if (!reserve.getText().isBlank()
						&& Money.parseDollars(reserve.getText()) < Money.parseDollars(start.getText())) {
					problem = "The reserve cannot be below the starting bid.";
				} else if (Money.parseDollars(step.getText()) <= 0) {
					problem = "The minimum raise must be more than $0.";
				}
			} catch (IllegalArgumentException ex) {
				problem = ex.getMessage();
			}
			if (problem != null) {
				error.setText(problem);
				e.consume();
			}
		});
		d.setResultConverter(bt -> {
			if (bt != list) {
				return null;
			}
			return new NewAuctionRequest(title.getText().trim(), Money.parseDollars(start.getText()),
					reserve.getText().isBlank() ? null : Money.parseDollars(reserve.getText()),
					Money.parseDollars(step.getText()),
					seconds[duration.getSelectionModel().getSelectedIndex()]);
		});
		Platform.runLater(title::requestFocus);
		d.showAndWait().ifPresent(listing -> conn.createAuction(listing)
				.whenComplete((v, err) -> Platform.runLater(() -> {
					if (err != null) {
						toast(LoginView.errorText(err), false);
						return;
					}
					applyAuction(v, false);
					selectedId = v.id;
					rebuildList();
					refreshDetail();
					toast("Listed " + v.title, true);
				})));
	}

	/** Admin only: suspend or un-suspend a user by name. */
	private void suspendDialog() {
		Dialog<String> d = dialog("Suspend or reinstate", "Admin: change a user's access");
		ButtonType apply = new ButtonType("Apply", ButtonBar.ButtonData.OK_DONE);
		d.getDialogPane().getButtonTypes().addAll(apply, ButtonType.CANCEL);
		TextField name = new TextField();
		name.setPromptText("Username");
		CheckBox suspended = new CheckBox("Suspended (cannot log in, bid or sell)");
		suspended.setSelected(true);
		d.getDialogPane().setContent(new VBox(12, name, suspended));
		d.setResultConverter(bt -> {
			if (bt != apply || name.getText().isBlank()) {
				return null;
			}
			return name.getText().trim();
		});
		d.showAndWait().ifPresent(user -> {
			boolean suspend = suspended.isSelected();
			conn.setSuspended(user, suspend).whenComplete((data, err) -> Platform.runLater(() ->
					toast(err != null ? LoginView.errorText(err) : (suspend ? "Suspended " : "Reinstated ") + user,
							err == null)));
		});
	}

	/**
	 * Admin only: asks the server to run every correctness rule against the live database and
	 * shows the result. Useful during the demo: run the bots, then show "All 6 rules hold".
	 */
	private void checkInvariants() {
		conn.checkInvariants().whenComplete((report, err) -> Platform.runLater(() -> {
			if (err != null) {
				toast(LoginView.errorText(err), false);
				return;
			}
			Alert a = new Alert(report.ok() ? Alert.AlertType.INFORMATION : Alert.AlertType.WARNING);
			a.initOwner(app.stage());
			a.getDialogPane().getStylesheets().add(GavelApp.CSS);
			a.setTitle("Correctness check");
			a.setHeaderText(report.ok() ? "PASS: every correctness rule holds"
					: "FAIL: " + report.problems().size() + " problem(s) found");
			a.setContentText(report.ok()
					? "Money conserved, wallets match the ledger, escrow matches bids, bids rise by the minimum step, "
							+ "each auction shows its last bid, and every sold auction was settled exactly once."
					: String.join("\n", report.problems()));
			a.showAndWait();
		}));
	}

	private static Label formLabel(String text) {
		Label l = new Label(text);
		l.getStyleClass().add("field-label");
		return l;
	}

	// ---------- Toast ----------

	/** A short pop-up message in the corner that fades away after a few seconds. */
	private void toast(String text, boolean success) {
		toastText.setText(text);
		toast.getStyleClass().setAll("toast", success ? "success" : "error");
		if (toastAnim != null) {
			toastAnim.stop();
		}
		// Fade in while rising 12 px, stay 3 seconds, then fade out.
		toast.setTranslateY(12);
		FadeTransition fadeIn = new FadeTransition(Duration.millis(180), toast);
		fadeIn.setToValue(1);
		TranslateTransition rise = new TranslateTransition(Duration.millis(180), toast);
		rise.setToY(0);
		FadeTransition out = new FadeTransition(Duration.millis(400), toast);
		out.setToValue(0);
		toastAnim = new SequentialTransition(new ParallelTransition(fadeIn, rise),
				new PauseTransition(Duration.seconds(3)), out);
		toastAnim.play();
	}

	private static String dollars(long cents) {
		return java.math.BigDecimal.valueOf(cents, 2).toPlainString();
	}
}
