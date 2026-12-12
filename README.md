# Gavel: Correctness Under Concurrency in a Live Auction House

CS6103 Intro to Java, final project. Upasana Chakraborty, NYU Tandon.

Gavel is a live auction house. Many people bid on the same item at the same moment, and the
engineering goal is **correctness under concurrency**: no lost bids, exactly one leader per
auction, escrow that always matches, no money created or destroyed, and every auction settled
exactly once.

* **Server:** Spring Boot (REST API, WebSocket, dependency injection, typed settings, a scheduled task).
* **Database:** MySQL through plain JDBC and a HikariCP pool. Every SQL statement, row lock and transaction is hand-written and visible.
* **Client:** a JavaFX desktop app that talks to the server with Java's own `HttpClient` and `WebSocket`.

Spring handles the plumbing (HTTP, JSON, threads). Everything that makes Gavel correct is
ordinary Java in `gavel.server.db` and `gavel.server.service`.

![Live outbid notice](docs/outbid-live.png)

---

## 1. Architecture

```
  JavaFX app (gavel.client.ui)                 bots (gavel.tools.BotLoadTest)
        |   GavelApi: java.net.http HttpClient + WebSocket
        |   REST  /api/...  (actions)          WebSocket /ws  (live events)
        v                                         ^
  +-----------------------------------------------|-------------------+
  | Spring Boot (GavelServerApplication, port 8080)                     |
  |   web:   AuthController  WalletController  AuctionController       |
  |          AdminController  ApiErrors  TokenStore  AccountResolver   |
  |   live:  LiveSocketHandler -> WebSocketSink (per-client queue)     |
  |   config: GavelProperties  ServerConfig  AuctionCloser (@Scheduled)|
  +---------------------------------+-----------------------------------+
                                    v
  +---------------------------------------------------------------------+
  | AuctionHouse (facade): check caller -> service -> commit -> publish |
  |   AuthService  WalletService  AuctionService (locks, escrow)        |
  |   EventPublisher -> every connected window                          |
  +---------------------------------+-----------------------------------+
                                    v
  Database (HikariCP, inTransaction with deadlock retry) + DAOs (SQL)
                                    v
  MySQL (InnoDB): users, auctions, bids, ledger
  SELECT ... FOR UPDATE row locks, UNIQUE and CHECK constraints
```

### Where the Spring Boot knowledge is

| Spring feature | Where |
|---|---|
| `@SpringBootApplication`, component scan, auto-configuration | `GavelServerApplication` |
| Dependency injection through constructors | every `@Service`, `@Repository`, `@Component`, controller |
| `@Configuration` and `@Bean` methods | `ServerConfig` (database pool, password hasher, AuctionService) |
| Typed settings with `@ConfigurationProperties` (a record) | `GavelProperties` + `application.properties` |
| `@RestController`, `@GetMapping`, `@PostMapping`, `@PutMapping`, `@PathVariable`, `@RequestBody`, `@ResponseStatus` | `gavel.server.web` |
| Global error handling with `@RestControllerAdvice` and `@ExceptionHandler` | `ApiErrors` |
| A custom `HandlerMethodArgumentResolver` (controllers receive the logged-in `Account`) | `AccountResolver`, `WebConfig` |
| WebSocket with `@EnableWebSocket` and a `TextWebSocketHandler` | `WebSocketConfig`, `LiveSocketHandler` |
| `@Scheduled` background task | `AuctionCloser` |
| `ApplicationRunner` start-up task | `StartupTasks` |
| Starting the real app in a test on a random port | `GavelEndToEndTest` |

---

## 2. Setup (once)

### 2.1 What you need
* Java 17 or newer (JDK)
* MySQL 8.0.16 or newer (tested with 9.7). On a Mac: the installer from mysql.com, or `brew install mysql` then `brew services start mysql`.
* Eclipse IDE for Java Developers (includes Maven support)

### 2.2 Create the databases
Open a MySQL prompt as root (`mysql -u root -p`, or a query tab in MySQL Workbench) and run:

```sql
CREATE DATABASE gavel;
CREATE DATABASE gavel_test;
CREATE USER 'gavel'@'localhost' IDENTIFIED BY 'gavel';
GRANT ALL PRIVILEGES ON gavel.* TO 'gavel'@'localhost';
GRANT ALL PRIVILEGES ON gavel_test.* TO 'gavel'@'localhost';
```

If you get "user already exists", skip the `CREATE USER` line. Tables are created automatically
when the server starts (`src/main/resources/schema.sql`). `gavel_test` is wiped by the tests.
All settings are in `src/main/resources/application.properties`.

### 2.3 Import into Eclipse
1. Remove any older Gavel project from the workspace (right-click, Delete, and do **not** tick "Delete project contents on disk").
2. **File > Import > Maven > Existing Maven Projects**, choose the `Gavel` folder, Finish.
3. Wait for "Building workspace" to finish (the first time, Maven downloads Spring Boot). If anything is red: right-click the project, **Maven > Update Project**, tick "Force Update", OK.

---

## 3. Running

1. Run `gavel.server.GavelServerApplication` (right-click, **Run As > Java Application**). The console ends with `Gavel server ready`.
2. Run `gavel.client.ui.Launcher` (not GavelApp; see the comment in Launcher). Create an account, add funds, list an item.
3. Run `Launcher` again for a second window, log in as another user and bid. Both windows update live.

Admin login: `admin` / `admin123` (from `application.properties`). The admin's user menu has
"Suspend or reinstate a user" and **"Check correctness (invariants)"**.

Command line alternative: `mvn spring-boot:run` (server), `mvn javafx:run` (client), `mvn clean test` (tests).

---

## 4. The correctness demo

1. Run `gavel.tools.ResetDatabase`, start the server, then run `gavel.tools.BotLoadTest`.
   30 bots, each with its own HTTP connection and live WebSocket, bid against each other for 20 seconds; then the invariant checker runs: **PASS**.
2. Stop the server, run `ResetDatabase`, and start the server with the program argument `--gavel.unsafe=true` (Run Configurations > Arguments). This switches the row locks off.
3. Run `BotLoadTest` again: **FAIL**, with a list of broken rules.

Measured on the development machine (30 bots, 10 s, 3 auctions): safe mode PASS; unsafe mode FAIL
with 18 broken rules (some unsafe bids were even stopped by MySQL's CHECK constraints). Same
code, same load; only the locks differ. Throughput depends on the machine, so measure your own.

---

## 5. How correctness is enforced

| Rule | How |
|---|---|
| One bid at a time per auction | `SELECT ... FOR UPDATE` on the auction row before any check (`AuctionDao.lockById`). |
| No deadlocks | Every transaction locks the auction first, then users by ascending id (`UserDao.lockByIds`). Tests assert the deadlock-retry counter stays 0. |
| All or nothing | Each bid, close and deposit is one database transaction (`Database.inTransaction`). |
| Only row locks, no gap locks | Connections use READ COMMITTED isolation (`Database`). |
| You cannot spend money twice | Escrow: a leading bid moves money from balance to held; being outbid returns it. |
| Retries are safe | Each bid carries a `clientBidId`; `UNIQUE (bidder_id, client_bid_id)` blocks duplicates. |
| Exactly-once settlement | The closer re-checks `status = OPEN` under the row lock; only the first close settles. |
| Anti-sniping | A bid in the last 30 s moves the end to 30 s from now, in the same UPDATE. |
| Last line of defence | `CHECK (balance_cents >= 0)` and similar constraints in `schema.sql`. |
| Screens never show uncommitted data | Events are published only after the transaction commits. |
| One slow client cannot slow the others | Each WebSocket client has its own bounded queue; a client 2,000 messages behind is disconnected. |

`InvariantChecker` proves the rules with SQL: money conserved, each wallet matches its ledger,
escrow matches bids, bids rise by the minimum step, each auction shows its last bid, and exactly
one payment and payout per sold auction.

---

## 6. REST API

All bodies are JSON. After login, send `Authorization: Bearer <token>`.
Errors always look like `{"error": "Bid must be at least $61.00"}`.

| Method | Path | Body | Answer |
|---|---|---|---|
| POST | `/api/register` | `{username, password}` | 201 |
| POST | `/api/login` | `{username, password}` | `{token, wallet}` |
| POST | `/api/logout` | | 204 |
| GET | `/api/wallet` | | wallet |
| POST | `/api/wallet/deposit` | `{amountCents}` | wallet |
| GET | `/api/auctions` | | list of auctions |
| GET | `/api/auctions/{id}` | | one auction |
| POST | `/api/auctions` | `{title, startPriceCents, durationSeconds, reserveCents?, minIncrementCents?}` | 201, auction |
| POST | `/api/auctions/{id}/bids` | `{amountCents, clientBidId}` | `{duplicate}` |
| POST | `/api/auctions/{id}/cancel` | | 204 (admin) |
| PUT | `/api/admin/users/{username}/suspended` | `{suspended}` | 204 (admin) |
| GET | `/api/admin/invariants` | | `{ok, problems}` (admin) |

Status codes: 400 rule broken or bad input, 401 not logged in, 403 not allowed, 404 not found.

**Live events:** `ws://localhost:8080/ws?token=<token>` receives
`{"type":"AUCTION_EVENT","auction":{...}}` (everyone) and `{"type":"WALLET_EVENT","wallet":{...}}`
(only the wallet's owner).

---

## 7. Tests

99 JUnit 5 tests. Tests tagged `database` need MySQL and `gavel_test`; without them they are
**skipped**, not failed. In Eclipse: right-click `src/test/java`, **Run As > JUnit Test**.

| Test class | What it checks |
|---|---|
| `MoneyTest`, `AuctionViewTest`, `PasswordHasherTest`, `UiFormatTest`, `DatabaseScriptTest` | Cents parsing and formatting, minimum bid, JSON round trip, pepper + BCrypt, countdown text, splitting schema.sql. |
| `TokenStoreTest` | Login tokens: creation, sliding expiry (fake clock), logout, suspension. |
| `AuthAndWalletTest` | Registration rules, taken usernames, same message for wrong password and unknown user, suspension, deposits. |
| `InvariantCheckerTest` | Corrupts data on purpose; each rule must be reported. |
| `AuctionServiceConcurrencyTest` | 25 bidders at the same instant, 10 threads closing one auction (settled once), a bid retried 8 times (applied once), 500 concurrent deposits, cross-bidding without deadlocks, anti-sniping, business rules. |
| `AuctionHouseTest` | Who receives which live event, closing and settlement, permissions, duplicate bids. |
| `GavelEndToEndTest` | The real Spring Boot server on a free port: REST status codes, idempotent bids, admin, live WebSocket events, a WebSocket without a token is refused, 12 clients bidding for 3 s with invariants holding and no deadlock retries. |

---

## 8. Logging

SLF4J with Logback (`src/main/resources/logback.xml`, picked up by Spring Boot automatically).
Console: short coloured lines. File: `logs/gavel-YYYY-MM-DD.log`, kept 7 days. Set the `gavel`
logger to `DEBUG` to see every bid.

---

## 9. Code map

| Package | Classes |
|---|---|
| `gavel.common` | `Money`, `AuctionView`, `WalletView`, `LiveEvents`, `Json`, `api.ApiTypes` |
| `gavel.server` | `GavelServerApplication` |
| `gavel.server.config` | `GavelProperties`, `ServerConfig`, `AuctionCloser`, `StartupTasks` |
| `gavel.server.db` | `Database`, `UserDao`, `AuctionDao`, `BidDao`, `LedgerDao`, `UserRow`, `AuctionRow`, `InvariantChecker` |
| `gavel.server.service` | `AuctionHouse`, `Account`, `AuthService`, `WalletService`, `AuctionService`, `PasswordHasher`, `ServiceException` |
| `gavel.server.events` | `EventSink`, `EventPublisher` |
| `gavel.server.web` | `AuthController`, `WalletController`, `AuctionController`, `AdminController`, `ApiErrors`, `TokenStore`, `AccountResolver`, `WebConfig`, `Inputs` |
| `gavel.server.live` | `WebSocketConfig`, `LiveSocketHandler`, `WebSocketSink` |
| `gavel.client` | `GavelApi` |
| `gavel.client.ui` | `Launcher`, `GavelApp`, `LoginView`, `MainView`, `AuctionCell`, `UiFormat`, `gavel.css` |
| `gavel.tools` | `BotLoadTest`, `CheckInvariants`, `ResetDatabase`, `Settings` |

## 10. Known limits

* Login tokens live in memory, so restarting the server logs everyone out.
* One server process; several would need shared token storage and a shared event channel.
* The OUTBID and LOST labels only know about bids placed in the current session.
* Play money only.

## 11. AI assistance

Parts of this code, its comments and this README were written with the help of an AI assistant
(Claude). I reviewed, ran and tested everything and can explain every part.
