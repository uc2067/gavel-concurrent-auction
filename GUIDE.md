# Five-day plan: own Gavel and present it

The code is complete and tested (99 tests on MySQL). These five days are for running it,
understanding every layer well enough to explain it without notes, measuring it, and preparing
the presentation and report. Each day ends with a checkpoint: if you can do it, move on.

---

## Day 1: Set up and run everything

**Goal:** the whole system runs on your Mac.

1. Make sure MySQL is running and you know the root password. Create the databases and user (README section 2.2). Check with `mysql -u gavel -pgavel gavel -e "select 1"`.
2. Import the project into Eclipse (README section 2.3).
3. Right-click `src/test/java`, **Run As > JUnit Test**. Expect 99 green.
4. Run `GavelServerApplication`, then `Launcher` three times (three windows). Window 1: register `alice` and list an item for 2 minutes. Window 2: register `bob`, add $500, bid. Window 3: register `carol`, add $500, outbid bob. Watch bob's window show OUTBID and his escrow return to his balance.
5. Let the auction end. Check the seller's balance went up and the winner's escrow went down. Log in as `admin` and use **Check correctness** in the user menu.
6. Run the demo in README section 4 (safe PASS, unsafe FAIL). Write down your own numbers.
7. Open MySQL Workbench and look at the four tables while things happen: `users`, `auctions`, `bids`, `ledger`.

**Read today:** `README.md`, `schema.sql`, `application.properties`.

**Checkpoint:** you can start the server and two clients, and you have your own PASS and FAIL numbers.

---

## Day 2: Database and transactions (the core of the grade)

**Read, in this order:** `schema.sql`, `Database`, `UserDao`, `AuctionDao`, `AuctionService.placeBid`, `AuctionService.finish`, `InvariantChecker`.

Things you must be able to explain:
* Why money is a `long` of cents, never a `double` (`Money`).
* What a transaction is and what `inTransaction` does: borrow a connection, `setAutoCommit(false)`, commit or rollback, retry on MySQL error 1213 (deadlock).
* What `SELECT ... FOR UPDATE` does, and why the auction row is locked **before** checking the price.
* The lock order rule (auction first, then users by ascending id) and why it prevents deadlock. Draw the T1/T2 example from the `UserDao.lockByIds` comment.
* Why READ COMMITTED isolation (row locks only, no gap locks).
* Escrow: walk through the four money moves (HOLD, RELEASE, PAYMENT, PAYOUT) with numbers.
* Idempotent bids: what `clientBidId` and the UNIQUE constraint protect against.
* Exactly-once settlement: why ten threads closing one auction still pay the seller once.

**Exercise:** open two MySQL terminals (or two Workbench tabs). In the first:
`START TRANSACTION; SELECT * FROM auctions WHERE id = 1 FOR UPDATE;`
Run the same two statements in the second. The second one **waits**. Type `COMMIT;` in the first
and watch the second continue. That is the whole idea, live.

**Checkpoint:** explain `placeBid` line by line out loud without looking.

---

## Day 3: Spring Boot, threads and live updates

**Read, in this order:** `GavelServerApplication`, `GavelProperties`, `ServerConfig`, `AuctionController`, `AccountResolver`, `TokenStore`, `ApiErrors`, `AuctionHouse`, `EventPublisher`, `LiveSocketHandler`, `WebSocketSink`, `AuctionCloser`.

Trace one bid from click to screen and be able to tell it as a story:
1. `MainView.placeBid` calls `GavelApi.placeBid` (Java HttpClient, async).
2. Spring receives `POST /api/auctions/7/bids` on one of its worker threads.
3. `AccountResolver` turns the Bearer token into an `Account`.
4. `AuctionController.bid` calls `AuctionHouse.placeBid`.
5. `AuctionService.placeBid` runs one transaction with row locks, and it commits.
6. `EventPublisher.auctionChanged` turns the new view into JSON once and hands it to every `WebSocketSink`.
7. Each sink's queue is drained to its WebSocket; every `GavelApi` receives it and `MainView` updates via `Platform.runLater`.

Things you must be able to explain:
* What `@SpringBootApplication`, `@Service`, `@Repository`, `@Bean`, `@ConfigurationProperties`, `@RestController`, `@RestControllerAdvice`, `@Scheduled` each do in this project.
* Constructor injection, and why it makes the tests easy (`AuctionHouseTest` wires everything by hand).
* Spring runs many requests at the same time on different threads. That is exactly why the database locks are needed.
* Why a WebSocket for live events (server can push; no polling).
* `volatile`, `ConcurrentHashMap`, `AtomicBoolean`, `CountDownLatch`, `CompletableFuture`: where each is used and why.

**Checkpoint:** draw the architecture diagram from README section 1 from memory and tell the bid story.

---

## Day 4: The client, plus one feature you write yourself

**Read:** `GavelApi`, `GavelApp`, `Launcher`, `LoginView`, `MainView` (class comment first, then `wireConnection`, `applyAuction`, `placeBid`), `AuctionCell`, `gavel.css`.

Things you must be able to explain:
* The JavaFX Application Thread, and why every server event goes through `Platform.runLater`.
* Why the UI never blocks on the network (CompletableFuture callbacks).
* The version rule: why an older AuctionView is ignored.
* ListView cell reuse in `AuctionCell.updateItem`.

**Your own feature (recommended, 3 to 4 hours): "Recent bids" for the selected auction.**
Writing one feature through every layer is the best proof that you understand the code.
1. `BidDao`: `recent(Connection c, long auctionId, int limit)` with
   `SELECT u.username, b.amount_cents, b.created_at FROM bids b JOIN users u ON u.id = b.bidder_id WHERE b.auction_id = ? ORDER BY b.id DESC LIMIT ?`.
2. A small record for one row, for example `BidLine(String bidder, long amountCents)` in `ApiTypes`.
3. `AuctionService`: a read method that calls it with `db.read(...)`.
4. `AuctionHouse`: `recentBids(Account who, long auctionId)` with `requireLogin`.
5. `AuctionController`: `@GetMapping("/{id}/bids")` returning the list.
6. `GavelApi`: `recentBids(long auctionId)` returning `CompletableFuture<List<BidLine>>`.
7. `MainView`: when an auction is selected (and after each AUCTION_EVENT for it), request it and show the rows in a small `ListView` under the bid box.
8. A test in `AuctionHouseTest`: place three bids, check the list comes back newest first.

If you get stuck on a step, ask me about that step.

**Checkpoint:** your feature works and its test is green.

---

## Day 5: Measure, report, rehearse

1. Run `BotLoadTest` three times in safe mode and three in unsafe mode. Put the numbers in a table (bids accepted, PASS/FAIL, number of broken rules).
2. Take your own screenshots: login, main screen dark and light, an OUTBID notice, the admin correctness check, the PASS and FAIL console output.
3. Update the project report with the numbers and screenshots.
4. Prepare 8 to 10 slides: problem, architecture, what Spring does vs what I wrote, the race condition (unsafe demo), the fix (locks + lock order), escrow, exactly-once settlement, tests, results, what I would do next.
5. Rehearse the live demo twice, timed. Keep `ResetDatabase` ready in case the demo data gets messy.

**Checkpoint:** you can give the demo and answer the questions below without notes.

---

## Questions the professor is likely to ask

**What does Spring Boot do here, and what did you write yourself?**
Spring receives HTTP requests, turns JSON into Java records and back, runs the WebSocket, creates
the objects and connects them (dependency injection), reads the settings and runs the scheduler.
I wrote the business logic: the SQL, the row locks and lock order, the transactions with deadlock
retry, escrow, settlement, the live-event publisher with per-client queues, the invariant checker,
the JavaFX client and the tests.

**Why plain JDBC instead of JPA/Hibernate?**
The project is about correctness under concurrency, so the exact SQL and the exact locks matter.
With JDBC every `SELECT ... FOR UPDATE` is visible and testable; an ORM would hide when and in
what order rows are locked.

**Why not Spring's `@Transactional`?**
It would work, but it hides begin, commit, rollback and retry behind a proxy. `Database.inTransaction`
shows every step, including the retry on MySQL deadlock error 1213.

**Spring handles requests on many threads. Is that a problem?**
That is exactly the situation the project is built for. Two bids on the same auction can arrive on
two threads at the same instant; the auction row lock makes the second wait for the first.

**Why not `synchronized` in Java instead of database locks?**
`synchronized` only protects one JVM's memory. The data lives in MySQL, and a second server or
MySQL Workbench would bypass Java locks entirely. Row locks protect the data itself.

**Why lock the auction row before checking the bid?**
If you check first and lock later, another bid can slip in between the check and the update (a
"check-then-act" race). Locking first makes the check and the update one indivisible step.

**How do you know there are no deadlocks?**
A deadlock needs a cycle of waits. Every transaction takes locks in the same global order (auction,
then users by ascending id), so a cycle cannot form. The tests also assert that the deadlock-retry
counter stays 0 under load.

**What if the network drops after the server applied a bid but before the client got the answer?**
The client can resend the same request. The `clientBidId` makes the second copy a no-op (it is
reported as `duplicate:true`), so the bid is applied exactly once.

**What happens if two threads try to close the same auction?**
Both lock the auction row; the second waits. The first settles and marks it CLOSED. The second
then sees CLOSED and does nothing. The seller is paid exactly once.

**How do you show your system is correct, not just claim it?**
The invariant checker proves six rules with SQL after a heavy load test, and the admin can run it
from the app. Unsafe mode, which removes only the locks, breaks those rules, so the locks are shown
to be the reason it works.

**Why constructor injection?**
Every dependency is visible in the constructor, fields can be `final`, and tests can pass their own
objects (a test database, a fast password hasher) without any Spring at all.

**How are passwords stored?**
HMAC-SHA256 with a server-side pepper, then BCrypt with a per-user salt. The database never contains
a password, and a stolen database alone is not enough to start guessing.
