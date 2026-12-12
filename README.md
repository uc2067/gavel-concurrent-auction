# Gavel: Correctness Under Concurrency in a Live Auction House

CS6103 Intro to Java, final project. Upasana Chakraborty, NYU Tandon.

![Live outbid notice](docs/outbid-live.png)

## Overview

Gavel is a live auction house. Users create an account, add play money to a wallet, list items
for sale and bid on other people's items. Every open window updates live when someone bids.

The hard part, and the point of the project, is **correctness under concurrency**. Many people
can bid on the same item at the same moment, so Gavel must guarantee:

* no bid is lost, and each auction has exactly one leader;
* money is never created or destroyed, and the money held for bids (escrow) always matches;
* every auction is settled exactly once.

It does this with database transactions, row locks (`SELECT ... FOR UPDATE`) taken in a fixed
order, and database constraints. A bot load test proves it: with locks on, the invariant checker
says **PASS**; with locks switched off (`--gavel.unsafe=true`), the same load gives **FAIL**.

* **Server:** Spring Boot (REST API, WebSocket, dependency injection, typed settings, a scheduled task).
* **Database:** MySQL through plain JDBC and a HikariCP pool. Every SQL statement, row lock and transaction is hand-written and visible.
* **Client:** a JavaFX desktop app that talks to the server with Java's own `HttpClient` and `WebSocket`.

## Java features covered

1. **Classes, objects and packages**: code split into packages such as `gavel.server.db`, `gavel.server.service`, `gavel.client.ui`.
2. **Interfaces and inheritance**: `EventSink` is implemented by `WebSocketSink`; `LiveSocketHandler` extends `TextWebSocketHandler`.
3. **Records** (immutable data classes): `Account`, `GavelProperties`, the request/response types in `ApiTypes`.
4. **Enums**: `ServiceException.Reason`, the list filter in `MainView`.
5. **Custom exceptions**: `ServiceException` (a `RuntimeException`) with one global handler in `ApiErrors`.
6. **Generics**: `Database.inTransaction(...)` returns any type `<T>`.
7. **Lambdas, functional interfaces and method references**: the `@FunctionalInterface` `Work` in `Database`, `::` in `AuctionService`, `MainView`.
8. **Collections and streams**: `List`, `Map`, `List.of`, `stream()`, `Comparator` for sorting auctions in `MainView`.
9. **try-with-resources and AutoCloseable**: JDBC connections and statements in the DAOs; `Database` and `GavelApi` are `AutoCloseable`.
10. **Multithreading**: threads and thread pools (`ExecutorService` in `LiveSocketHandler`, `new Thread` in `BotLoadTest`).
11. **Thread-safe classes**: `ConcurrentHashMap` (`TokenStore`, `EventPublisher`), `AtomicLong`/`AtomicInteger` (`Database` retry counter), a bounded `BlockingQueue` per WebSocket client (`WebSocketSink`), `volatile` flags.
12. **Thread coordination in tests**: `CountDownLatch` makes 25 bidders fire at the same instant (`AuctionServiceConcurrencyTest`).
13. **Asynchronous code**: `CompletableFuture` in the client (`GavelApi`, `LoginView`) so the window never freezes.
14. **JDBC**: `PreparedStatement` for every query (no SQL injection), in `UserDao`, `AuctionDao`, `BidDao`, `LedgerDao`.
15. **Transactions**: manual `setAutoCommit(false)`, `commit`, `rollback`, READ COMMITTED isolation, and automatic retry on MySQL deadlock (`Database`).
16. **Row locks and lock ordering**: `SELECT ... FOR UPDATE` on the auction first, then users by ascending id, so no deadlocks (`AuctionDao.lockById`, `UserDao.lockByIds`).
17. **Idempotency**: each bid carries a `clientBidId`; a `UNIQUE` key stops a retried bid from counting twice.
18. **Connection pool**: HikariCP, set up in `ServerConfig`.
19. **Date and time API**: `Instant`, `Duration`, `Clock` for auction end times, anti-sniping and token expiry (`AuctionService`, `TokenStore`).
20. **Security**: passwords hashed with BCrypt plus a secret pepper (`PasswordHasher`); login tokens from `SecureRandom` (`TokenStore`).
21. **Money as whole cents** (`long`), never `double`: `Money`.
22. **Spring Boot dependency injection**: constructor injection in every `@Service`, `@Repository`, `@Component`; `@Configuration` and `@Bean` in `ServerConfig`.
23. **REST API**: `@RestController`, `@GetMapping`, `@PostMapping`, `@PathVariable`, `@RequestBody` (`gavel.server.web`).
24. **WebSocket** for live updates: `WebSocketConfig`, `LiveSocketHandler` on the server; `java.net.http.WebSocket` in the client.
25. **Java HTTP client**: `java.net.http.HttpClient` in `GavelApi`.
26. **JSON**: Jackson converts objects to and from JSON (`Json`, `ApiTypes`).
27. **Scheduled background task**: `@Scheduled` in `AuctionCloser` closes auctions when time runs out.
28. **Typed configuration**: `@ConfigurationProperties` record `GavelProperties` read from `application.properties`.
29. **JavaFX GUI**: windows, list cells and CSS (`GavelApp`, `LoginView`, `MainView`, `AuctionCell`, `gavel.css`); `Platform.runLater` to update the screen from other threads; a `Timeline` that ticks the countdowns every second.
30. **Logging**: SLF4J with Logback (`logback.xml`).
31. **Unit and integration testing with JUnit 5**: `@Test`, `@ParameterizedTest`, `@Tag("database")`, plus an end-to-end test that starts the real server (`GavelEndToEndTest`).
32. **Maven build**: dependencies, plugins and per-OS profiles in `pom.xml`.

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

### 2.3 If your MySQL is not on port 3306
The default MySQL port is 3306. If yours is different (for example 3307), change the port in
both JDBC URLs in `src/main/resources/application.properties`:

```
gavel.db.url=jdbc:mysql://localhost:3307/gavel?allowPublicKeyRetrieval=true&useSSL=false
gavel.test.db-url=jdbc:mysql://localhost:3307/gavel_test?allowPublicKeyRetrieval=true&useSSL=false
```

### 2.4 Apple Silicon Macs (M1 to M4)
Run the JavaFX client on JDK 21 and use the Maven profile `mac-apple-silicon`
(in Eclipse: right-click the project, **Maven > Select Maven Profiles**, tick `mac-apple-silicon`,
untick `mac-intel`). If JavaFX still fails to start, delete the folder `~/.openjfx/cache` and try again.

### 2.5 Import into Eclipse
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
