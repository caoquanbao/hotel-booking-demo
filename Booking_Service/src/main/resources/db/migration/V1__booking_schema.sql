-- Booking service schema (database booking_db). Owns: hotel catalogue, authoritative room inventory, bookings,
-- payments, reviews and the reviewer read model. No other service reads these tables.

CREATE TABLE hotels (
    id             BIGINT AUTO_INCREMENT PRIMARY KEY,
    external_code  VARCHAR(64)  NULL COMMENT 'partner/channel-manager hotel id, e.g. HOTEL-001',
    owner_user_id  BIGINT       NULL COMMENT 'Auth user id of the owner (role OWNER)',
    name           VARCHAR(255) NOT NULL,
    location       VARCHAR(255) NULL,
    latitude       DECIMAL(9, 6) NULL,
    longitude      DECIMAL(9, 6) NULL,
    created_at     TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_hotels_external UNIQUE (external_code),
    INDEX idx_hotels_location (location),
    INDEX idx_hotels_owner (owner_user_id)
);

CREATE TABLE room_types (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
    hotel_id             BIGINT        NOT NULL,
    external_code        VARCHAR(64)   NULL,
    name                 VARCHAR(255)  NOT NULL,
    base_price_per_night DECIMAL(19, 2) NOT NULL,
    CONSTRAINT fk_room_types_hotel FOREIGN KEY (hotel_id) REFERENCES hotels (id),
    CONSTRAINT uk_room_types_hotel_name UNIQUE (hotel_id, name),
    CONSTRAINT uk_room_types_hotel_external UNIQUE (hotel_id, external_code),
    CONSTRAINT chk_room_types_price CHECK (base_price_per_night > 0)
);

-- Invariant 1: 0 <= reserved_rooms <= total_rooms, enforced here and by conditional UPDATEs.
CREATE TABLE room_inventory (
    id                  BIGINT AUTO_INCREMENT PRIMARY KEY,
    room_type_id        BIGINT       NOT NULL,
    stay_date           DATE         NOT NULL,
    total_rooms         INT          NOT NULL,
    reserved_rooms      INT          NOT NULL DEFAULT 0,
    status              VARCHAR(8)   NOT NULL DEFAULT 'OPEN' COMMENT 'OPEN or CLOSED (stop-sell)',
    min_stay            INT          NULL,
    max_stay            INT          NULL,
    closed_to_arrival   BOOLEAN      NOT NULL DEFAULT FALSE,
    closed_to_departure BOOLEAN      NOT NULL DEFAULT FALSE,
    updated_at          TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_room_inventory_room_type FOREIGN KEY (room_type_id) REFERENCES room_types (id),
    CONSTRAINT uk_room_inventory_room_date UNIQUE (room_type_id, stay_date),
    CONSTRAINT chk_room_inventory_bounds CHECK (total_rooms >= 0 AND reserved_rooms >= 0 AND reserved_rooms <= total_rooms),
    CONSTRAINT chk_room_inventory_status CHECK (status IN ('OPEN', 'CLOSED')),
    CONSTRAINT chk_room_inventory_stay CHECK ((min_stay IS NULL OR min_stay >= 1) AND (max_stay IS NULL OR max_stay >= 1))
);

CREATE TABLE bookings (
    id                 BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id            BIGINT        NOT NULL COMMENT 'Auth user id (no FK: users live in auth_db)',
    hotel_id           BIGINT        NOT NULL,
    room_type_id       BIGINT        NOT NULL,
    check_in           DATE          NOT NULL,
    check_out          DATE          NOT NULL,
    nights             INT           NOT NULL,
    rooms              INT           NOT NULL,
    guest_count        INT           NOT NULL,
    currency           CHAR(3)       NOT NULL DEFAULT 'VND',
    base_price         DECIMAL(19, 2) NOT NULL,
    promotion_discount DECIMAL(19, 2) NOT NULL,
    tier_discount      DECIMAL(19, 2) NOT NULL,
    final_price        DECIMAL(19, 2) NOT NULL COMMENT 'amount the guest pays',
    commission_amount  DECIMAL(19, 2) NOT NULL COMMENT 'snapshot reused by payout (invariant 9)',
    hotel_payout       DECIMAL(19, 2) NOT NULL,
    status             VARCHAR(20)   NOT NULL,
    idempotency_key    VARCHAR(128)  NULL,
    request_hash       CHAR(64)      NULL,
    customer_email     VARCHAR(255)  NOT NULL COMMENT 'account e-mail from the access token',
    hold_expires_at    TIMESTAMP(3)  NOT NULL,
    confirmed_at       TIMESTAMP(3)  NULL,
    cancelled_at       TIMESTAMP(3)  NULL,
    completed_at       TIMESTAMP(3)  NULL,
    created_at         TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at         TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_bookings_hotel FOREIGN KEY (hotel_id) REFERENCES hotels (id),
    CONSTRAINT fk_bookings_room_type FOREIGN KEY (room_type_id) REFERENCES room_types (id),
    CONSTRAINT uk_bookings_user_idem UNIQUE (user_id, idempotency_key),
    CONSTRAINT chk_bookings_status CHECK (status IN ('PENDING_PAYMENT', 'CONFIRMED', 'CANCELLED', 'COMPLETED', 'EXPIRED', 'PAYMENT_FAILED')),
    CONSTRAINT chk_bookings_dates CHECK (check_out > check_in AND nights = DATEDIFF(check_out, check_in)),
    CONSTRAINT chk_bookings_quantities CHECK (rooms >= 1 AND guest_count >= 1),
    CONSTRAINT chk_bookings_money CHECK (final_price >= 0 AND commission_amount >= 0 AND hotel_payout >= 0),
    INDEX idx_bookings_user_created (user_id, created_at),
    INDEX idx_bookings_hotel_status (hotel_id, status),
    INDEX idx_bookings_status_hold (status, hold_expires_at),
    INDEX idx_bookings_status_checkout (status, check_out)
);

-- Invariant 4: one payment order per booking attempt, confirmed at most once (row lock + state check).
CREATE TABLE payments (
    id               BIGINT AUTO_INCREMENT PRIMARY KEY,
    booking_id       BIGINT        NOT NULL,
    provider         VARCHAR(16)   NOT NULL,
    order_id         VARCHAR(64)   NOT NULL,
    amount           DECIMAL(19, 2) NOT NULL,
    currency         CHAR(3)       NOT NULL DEFAULT 'VND',
    status           VARCHAR(20)   NOT NULL,
    provider_txn_id  VARCHAR(128)  NULL,
    failure_reason   VARCHAR(255)  NULL,
    paid_at          TIMESTAMP(3)  NULL,
    created_at       TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at       TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_payments_booking FOREIGN KEY (booking_id) REFERENCES bookings (id),
    CONSTRAINT uk_payments_order UNIQUE (order_id),
    CONSTRAINT uk_payments_booking UNIQUE (booking_id),
    CONSTRAINT chk_payments_provider CHECK (provider IN ('MOMO', 'VNPAY')),
    CONSTRAINT chk_payments_status CHECK (status IN ('PENDING', 'SUCCEEDED', 'FAILED', 'CANCELLED', 'EXPIRED', 'REFUND_PENDING')),
    CONSTRAINT chk_payments_amount CHECK (amount >= 0)
);

-- Every callback received, valid or not (forensics, replay analysis). Payload is stored without the signature.
CREATE TABLE payment_callbacks (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    provider        VARCHAR(16)  NOT NULL,
    order_id        VARCHAR(64)  NULL,
    signature_valid BOOLEAN      NOT NULL,
    outcome         VARCHAR(32)  NOT NULL,
    payload         JSON         NOT NULL,
    received_at     TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_payment_callbacks_order (order_id, received_at)
);

-- Read model of Auth users needed by review trust scoring (fed by auth.user.registered and local booking events).
CREATE TABLE reviewer_profiles (
    user_id                BIGINT       NOT NULL PRIMARY KEY,
    email                  VARCHAR(255) NULL,
    account_created_at     TIMESTAMP(3) NOT NULL,
    total_bookings         INT          NOT NULL DEFAULT 0,
    cancelled_bookings     INT          NOT NULL DEFAULT 0,
    verified_stays         INT          NOT NULL DEFAULT 0,
    review_count           INT          NOT NULL DEFAULT 0,
    helpful_votes_received INT          NOT NULL DEFAULT 0,
    ip_reputation_score    DOUBLE       NOT NULL DEFAULT 1,
    CONSTRAINT chk_reviewer_counters CHECK (total_bookings >= 0 AND cancelled_bookings >= 0 AND verified_stays >= 0 AND review_count >= 0)
);

CREATE TABLE reviews (
    id            BIGINT AUTO_INCREMENT PRIMARY KEY,
    hotel_id      BIGINT        NOT NULL,
    user_id       BIGINT        NOT NULL,
    star_rating   INT           NOT NULL,
    review_text   VARCHAR(3000) NOT NULL,
    trust_score   DOUBLE        NOT NULL,
    weight        DOUBLE        NOT NULL,
    ip_address    VARCHAR(64)   NOT NULL,
    verified_stay BOOLEAN       NOT NULL,
    created_at    TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_reviews_hotel FOREIGN KEY (hotel_id) REFERENCES hotels (id),
    CONSTRAINT chk_reviews_star CHECK (star_rating BETWEEN 1 AND 5),
    INDEX idx_reviews_hotel_created (hotel_id, created_at),
    INDEX idx_reviews_user_created (user_id, created_at),
    INDEX idx_reviews_ip_created (ip_address, created_at)
);

-- Updated with a single atomic upsert per review (no read-modify-write).
CREATE TABLE hotel_rating_summary (
    hotel_id     BIGINT       NOT NULL PRIMARY KEY,
    weighted_sum DOUBLE       NOT NULL,
    weight_sum   DOUBLE       NOT NULL,
    rating       DOUBLE       NOT NULL,
    review_count INT          NOT NULL,
    updated_at   TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_rating_hotel FOREIGN KEY (hotel_id) REFERENCES hotels (id)
);

-- Idempotency of partner inventory sync requests (request_id is chosen by the partner).
CREATE TABLE inventory_sync_requests (
    request_id   VARCHAR(128) NOT NULL PRIMARY KEY,
    hotel_id     BIGINT       NOT NULL,
    status       VARCHAR(16)  NOT NULL,
    processed_at TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3)
);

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
