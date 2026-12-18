-- Renter service schema (renter_db). Hotels and bookings are read models built from Booking events
-- (catalog.hotel.*, booking.*); Renter never reads booking_db (invariant 10).

-- ---------------------------------------------------------------- read models
CREATE TABLE hotels (
    hotel_id       BIGINT       NOT NULL PRIMARY KEY,          -- Booking's hotel id
    external_code  VARCHAR(64)  NULL,
    owner_user_id  BIGINT       NULL,
    name           VARCHAR(255) NOT NULL,
    location       VARCHAR(255) NULL,
    rating         DOUBLE       NOT NULL DEFAULT 0,
    review_count   INT          NOT NULL DEFAULT 0,
    updated_at     TIMESTAMP(3) NOT NULL,
    INDEX idx_hotels_owner (owner_user_id),
    INDEX idx_hotels_location (location)
);

CREATE TABLE booking_records (
    booking_id        BIGINT        NOT NULL PRIMARY KEY,
    hotel_id          BIGINT        NOT NULL,
    user_id           BIGINT        NOT NULL,
    check_in          DATE          NOT NULL,
    check_out         DATE          NOT NULL,
    currency          CHAR(3)       NOT NULL,
    final_price       DECIMAL(19,2) NOT NULL,
    commission_amount DECIMAL(19,2) NOT NULL,                  -- snapshot computed once by Booking (invariant 9)
    hotel_payout      DECIMAL(19,2) NOT NULL,
    status            VARCHAR(20)   NOT NULL,
    completed_at      TIMESTAMP(3)  NULL,
    updated_at        TIMESTAMP(3)  NOT NULL,
    CONSTRAINT chk_booking_records_status CHECK (status IN ('CONFIRMED', 'CANCELLED', 'REFUND_PENDING', 'COMPLETED')),
    INDEX idx_booking_records_payout (status, check_out, hotel_id)
);

-- ---------------------------------------------------------------- owner notifications
CREATE TABLE owner_notifications (
    id            BIGINT       NOT NULL AUTO_INCREMENT PRIMARY KEY,
    hotel_id      BIGINT       NOT NULL,
    booking_id    BIGINT       NOT NULL,
    message       VARCHAR(512) NOT NULL,
    created_at    TIMESTAMP(3) NOT NULL,
    is_read       BOOLEAN      NOT NULL DEFAULT FALSE,
    UNIQUE KEY uk_owner_notifications_booking (booking_id),
    INDEX idx_owner_notifications_hotel (hotel_id, created_at)
);

-- ---------------------------------------------------------------- ads
CREATE TABLE campaigns (
    id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    hotel_id       BIGINT        NOT NULL,
    owner_user_id  BIGINT        NOT NULL,
    bid_price      DECIMAL(19,2) NOT NULL,
    daily_budget   DECIMAL(19,2) NOT NULL,
    start_time     TIMESTAMP(3)  NOT NULL,
    end_time       TIMESTAMP(3)  NOT NULL,
    status         VARCHAR(16)   NOT NULL,
    created_at     TIMESTAMP(3)  NOT NULL,
    CONSTRAINT chk_campaign_status CHECK (status IN ('ACTIVE', 'PAUSED', 'ENDED')),
    CONSTRAINT chk_campaign_amounts CHECK (bid_price > 0 AND daily_budget > 0),
    CONSTRAINT chk_campaign_window CHECK (end_time > start_time),
    INDEX idx_campaign_hotel (hotel_id),
    INDEX idx_campaign_owner (owner_user_id),
    INDEX idx_campaign_status_time (status, start_time, end_time)
);

-- The database row is the source of truth for the balance (no cache in front of money).
CREATE TABLE campaign_wallets (
    campaign_id      BIGINT        NOT NULL PRIMARY KEY,
    balance          DECIMAL(19,2) NOT NULL,
    spent_total      DECIMAL(19,2) NOT NULL DEFAULT 0,
    updated_at       TIMESTAMP(3)  NOT NULL,
    CONSTRAINT fk_wallet_campaign FOREIGN KEY (campaign_id) REFERENCES campaigns (id),
    CONSTRAINT chk_wallet_non_negative CHECK (balance >= 0 AND spent_total >= 0)   -- invariant 7
);

-- Exactly one row per balance change; the unique reference makes every charge idempotent.
CREATE TABLE wallet_ledger (
    id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    campaign_id    BIGINT        NOT NULL,
    entry_type     VARCHAR(16)   NOT NULL,
    amount         DECIMAL(19,2) NOT NULL,                      -- signed: + funding, - charge
    balance_after  DECIMAL(19,2) NOT NULL,
    reference      VARCHAR(100)  NOT NULL,
    created_at     TIMESTAMP(3)  NOT NULL,
    CONSTRAINT fk_ledger_campaign FOREIGN KEY (campaign_id) REFERENCES campaigns (id),
    CONSTRAINT chk_ledger_type CHECK (entry_type IN ('FUND', 'CLICK_CHARGE')),
    UNIQUE KEY uk_wallet_ledger_reference (reference),
    INDEX idx_wallet_ledger_campaign (campaign_id, created_at)
);

-- One row per ad slot served by an auction; the id is the impression token the client sends back on click.
CREATE TABLE ad_impressions (
    id           CHAR(36)      NOT NULL PRIMARY KEY,
    campaign_id  BIGINT        NOT NULL,
    hotel_id     BIGINT        NOT NULL,
    city         VARCHAR(128)  NOT NULL,
    slot         INT           NOT NULL,
    ad_rank      DOUBLE        NOT NULL,
    click_price  DECIMAL(19,2) NOT NULL,
    created_at   TIMESTAMP(3)  NOT NULL,
    expires_at   TIMESTAMP(3)  NOT NULL,
    clicked_at   TIMESTAMP(3)  NULL,
    INDEX idx_impressions_campaign (campaign_id, created_at),
    INDEX idx_impressions_city (city, created_at)
);

CREATE TABLE ads_click_log (
    id             BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    impression_id  CHAR(36)      NOT NULL,
    campaign_id    BIGINT        NOT NULL,
    hotel_id       BIGINT        NOT NULL,
    user_id        BIGINT        NULL,
    click_time     TIMESTAMP(3)  NOT NULL,
    price_charged  DECIMAL(19,2) NOT NULL,
    charged        BOOLEAN       NOT NULL,
    UNIQUE KEY uk_click_impression (impression_id),                -- one click (and at most one charge) per impression
    INDEX idx_ads_click_campaign_time (campaign_id, click_time),
    INDEX idx_ads_click_hotel_time (hotel_id, click_time)
);

CREATE TABLE ads_auction_stats (
    city        VARCHAR(128)  NOT NULL PRIMARY KEY,
    avg_bid     DECIMAL(19,2) NOT NULL,
    p50_bid     DECIMAL(19,2) NOT NULL,
    p75_bid     DECIMAL(19,2) NOT NULL,
    p90_bid     DECIMAL(19,2) NOT NULL,
    avg_ctr     DOUBLE        NOT NULL,
    updated_at  TIMESTAMP(3)  NOT NULL
);

-- ---------------------------------------------------------------- payouts
CREATE TABLE hotel_payouts (
    id                  BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    hotel_id            BIGINT        NOT NULL,
    owner_user_id       BIGINT        NULL,
    cutoff_date         DATE          NOT NULL,
    total_amount        DECIMAL(19,2) NOT NULL,
    line_count          INT           NOT NULL,
    status              VARCHAR(16)   NOT NULL,
    transfer_reference  VARCHAR(100)  NULL,
    failure_reason      VARCHAR(255)  NULL,
    created_at          TIMESTAMP(3)  NOT NULL,
    paid_at             TIMESTAMP(3)  NULL,
    CONSTRAINT chk_hotel_payout_status CHECK (status IN ('PENDING', 'PROCESSING', 'PAID', 'FAILED')),
    CONSTRAINT chk_hotel_payout_amount CHECK (total_amount >= 0),
    UNIQUE KEY uk_hotel_payout_transfer (transfer_reference),
    INDEX idx_hotel_payout_hotel (hotel_id, created_at),
    INDEX idx_hotel_payout_status (status)
);

CREATE TABLE payout_lines (
    booking_id         BIGINT        NOT NULL PRIMARY KEY,           -- invariant 8: one payout line per booking
    payout_id          BIGINT        NOT NULL,
    booking_amount     DECIMAL(19,2) NOT NULL,
    commission_amount  DECIMAL(19,2) NOT NULL,
    hotel_net_amount   DECIMAL(19,2) NOT NULL,
    CONSTRAINT fk_payout_lines_payout FOREIGN KEY (payout_id) REFERENCES hotel_payouts (id),
    INDEX idx_payout_lines_payout (payout_id)
);

-- ---------------------------------------------------------------- partner verification (KYC)
-- Identity and bank numbers are stored AES-GCM encrypted; only the last 4 digits are kept in clear for display.
CREATE TABLE renter_verifications (
    id                    BIGINT        NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id               BIGINT        NOT NULL,
    cccd_encrypted        VARCHAR(255)  NOT NULL,
    cccd_last4            CHAR(4)       NOT NULL,
    mst_number            VARCHAR(14)   NOT NULL,                  -- tax codes are public business registry data
    bank_code             VARCHAR(16)   NOT NULL,
    bank_account_encrypted VARCHAR(255) NOT NULL,
    bank_account_last4    CHAR(4)       NOT NULL,
    account_holder_name   VARCHAR(255)  NULL,
    verification_status   VARCHAR(32)   NOT NULL,
    reason                VARCHAR(255)  NULL,
    created_at            TIMESTAMP(3)  NOT NULL,
    updated_at            TIMESTAMP(3)  NOT NULL,
    CONSTRAINT chk_renter_verification_status CHECK (verification_status IN
        ('PENDING', 'CCCD_VALID', 'MST_VALID', 'BANK_VERIFIED', 'VERIFIED', 'REJECTED')),
    INDEX idx_renter_verification_user (user_id, created_at)
);

-- ---------------------------------------------------------------- messaging / jobs (platform-common)
CREATE TABLE outbox_events (
    id              CHAR(36)     NOT NULL PRIMARY KEY,
    aggregate_type  VARCHAR(64)  NOT NULL,
    aggregate_id    VARCHAR(64)  NOT NULL,
    event_type      VARCHAR(128) NOT NULL,
    event_version   INT          NOT NULL,
    payload         JSON         NOT NULL,
    status          VARCHAR(16)  NOT NULL,
    attempts        INT          NOT NULL DEFAULT 0,
    next_attempt_at TIMESTAMP(3) NOT NULL,
    last_error      VARCHAR(500) NULL,
    created_at      TIMESTAMP(3) NOT NULL,
    published_at    TIMESTAMP(3) NULL,
    INDEX idx_outbox_pending (status, next_attempt_at, created_at),
    INDEX idx_outbox_published (status, published_at)
);

CREATE TABLE processed_events (
    event_id     CHAR(36)     NOT NULL,
    consumer     VARCHAR(64)  NOT NULL,
    processed_at TIMESTAMP(3) NOT NULL,
    PRIMARY KEY (event_id, consumer)
);

CREATE TABLE scheduler_locks (
    name         VARCHAR(64)  NOT NULL PRIMARY KEY,
    locked_until TIMESTAMP(3) NOT NULL,
    locked_by    VARCHAR(128) NOT NULL
);
