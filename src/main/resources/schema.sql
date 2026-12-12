-- Gavel schema for MySQL 8.0.16 or newer (InnoDB).
--
-- * All money is stored in whole cents (BIGINT), never floating point.
-- * Times are stored as epoch milliseconds (BIGINT, "_ms" columns) and compared with the
--   database clock, so time zones can never cause a wrong "has it ended?" answer.
-- * CHECK constraints are a last line of defence: MySQL itself refuses any change that would
--   make a balance or a held amount negative. (MySQL enforces CHECK from version 8.0.16.)
-- * ENGINE=InnoDB is required: it is MySQL's engine with transactions, row locks and
--   foreign keys. (It is the default; it is written out so nobody has to wonder.)
--
-- Every statement ends with ";" on its own logical line: Database.java splits the file there.

CREATE TABLE IF NOT EXISTS users (
    id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    username       VARCHAR(20)  NOT NULL UNIQUE,
    password_hash  VARCHAR(100) NOT NULL,
    role           VARCHAR(10)  NOT NULL DEFAULT 'USER',
    suspended      BOOLEAN      NOT NULL DEFAULT FALSE,
    balance_cents  BIGINT       NOT NULL DEFAULT 0,
    held_cents     BIGINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT users_role_ok      CHECK (role IN ('USER', 'ADMIN')),
    CONSTRAINT users_balance_ok   CHECK (balance_cents >= 0),
    CONSTRAINT users_held_ok      CHECK (held_cents >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS auctions (
    id                  BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    seller_id           BIGINT       NOT NULL,
    title               VARCHAR(100) NOT NULL,
    start_price_cents   BIGINT       NOT NULL,
    reserve_cents       BIGINT       NULL,
    min_increment_cents BIGINT       NOT NULL DEFAULT 100,
    current_price_cents BIGINT       NULL,
    current_bidder_id   BIGINT       NULL,
    version             BIGINT       NOT NULL DEFAULT 0,
    status              VARCHAR(10)  NOT NULL DEFAULT 'OPEN',
    ends_at_ms          BIGINT       NOT NULL,
    winner_id           BIGINT       NULL,
    created_at          TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT auctions_seller   FOREIGN KEY (seller_id)         REFERENCES users(id),
    CONSTRAINT auctions_bidder   FOREIGN KEY (current_bidder_id) REFERENCES users(id),
    CONSTRAINT auctions_winner   FOREIGN KEY (winner_id)         REFERENCES users(id),
    CONSTRAINT auctions_start_ok CHECK (start_price_cents > 0),
    CONSTRAINT auctions_res_ok   CHECK (reserve_cents IS NULL OR reserve_cents > 0),
    CONSTRAINT auctions_step_ok  CHECK (min_increment_cents > 0),
    CONSTRAINT auctions_price_ok CHECK (current_price_cents IS NULL OR current_price_cents > 0),
    CONSTRAINT auctions_status_ok CHECK (status IN ('OPEN', 'CLOSED', 'CANCELLED')),
    -- The closer asks "which OPEN auctions have ended?" twice a second; this index answers fast.
    INDEX auctions_status_ends (status, ends_at_ms)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS bids (
    id             BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    auction_id     BIGINT       NOT NULL,
    bidder_id      BIGINT       NOT NULL,
    amount_cents   BIGINT       NOT NULL,
    client_bid_id  VARCHAR(64)  NOT NULL,
    created_at     TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT bids_auction   FOREIGN KEY (auction_id) REFERENCES auctions(id),
    CONSTRAINT bids_bidder    FOREIGN KEY (bidder_id)  REFERENCES users(id),
    CONSTRAINT bids_amount_ok CHECK (amount_cents > 0),
    -- A retried bid (same bidder, same client bid id) can never be stored twice.
    CONSTRAINT bids_once      UNIQUE (bidder_id, client_bid_id),
    INDEX bids_by_auction (auction_id, id)
) ENGINE=InnoDB;

-- Append-only record of every money movement.
--   DEPOSIT  play money added to a wallet        (balance +)
--   HOLD     money held in escrow for a bid       (balance -, held +)
--   RELEASE  escrow returned when outbid/no sale  (held -, balance +)
--   PAYMENT  winner's escrow paid out at close    (held -)
--   PAYOUT   seller receives the winning price    (balance +)
CREATE TABLE IF NOT EXISTS ledger (
    id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id       BIGINT       NOT NULL,
    kind          VARCHAR(10)  NOT NULL,
    amount_cents  BIGINT       NOT NULL,
    auction_id    BIGINT       NULL,
    created_at    TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT ledger_user      FOREIGN KEY (user_id)    REFERENCES users(id),
    CONSTRAINT ledger_auction   FOREIGN KEY (auction_id) REFERENCES auctions(id),
    CONSTRAINT ledger_kind_ok   CHECK (kind IN ('DEPOSIT', 'HOLD', 'RELEASE', 'PAYMENT', 'PAYOUT')),
    CONSTRAINT ledger_amount_ok CHECK (amount_cents > 0),
    INDEX ledger_by_user (user_id),
    INDEX ledger_by_auction (auction_id)
) ENGINE=InnoDB;
