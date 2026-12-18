-- Auth service schema (database: auth_db). Owned exclusively by Auth_Service.
-- Trust-score counters that used to live on users (total_bookings, review_count, ...) moved to booking_db.reviewer_profiles.

CREATE TABLE users (
    id                        BIGINT AUTO_INCREMENT PRIMARY KEY,
    email                     VARCHAR(255) NOT NULL,
    password_hash             VARCHAR(255) NULL COMMENT 'NULL for Google-only accounts',
    provider                  VARCHAR(16)  NOT NULL,
    role                      VARCHAR(16)  NOT NULL,
    email_verified            BOOLEAN      NOT NULL DEFAULT FALSE,
    password_changed_at       TIMESTAMP(3) NULL,
    token_version             BIGINT       NOT NULL DEFAULT 0 COMMENT 'bumped to revoke all access tokens',
    auth_status               VARCHAR(16)  NOT NULL DEFAULT 'NORMAL',
    failed_password_attempts  INT          NOT NULL DEFAULT 0,
    failed_otp_attempts       INT          NOT NULL DEFAULT 0,
    lock_until                TIMESTAMP(3) NULL,
    otp_cooldown_until        TIMESTAMP(3) NULL,
    created_at                TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at                TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_users_email UNIQUE (email),
    CONSTRAINT chk_users_provider CHECK (provider IN ('LOCAL', 'GOOGLE')),
    CONSTRAINT chk_users_role CHECK (role IN ('USER', 'OWNER', 'ADMIN')),
    CONSTRAINT chk_users_auth_status CHECK (auth_status IN ('NORMAL', 'OTP_REQUIRED')),
    CONSTRAINT chk_users_counters CHECK (failed_password_attempts >= 0 AND failed_otp_attempts >= 0)
);

CREATE TABLE refresh_tokens (
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    token_hash      CHAR(64)     NOT NULL,
    user_id         BIGINT       NOT NULL,
    family_id       CHAR(36)     NOT NULL COMMENT 'all tokens produced by rotation from one login',
    expires_at      TIMESTAMP(3) NOT NULL,
    revoked_at      TIMESTAMP(3) NULL,
    revoked_reason  VARCHAR(32)  NULL COMMENT 'ROTATED, LOGOUT, REUSE_DETECTED, PASSWORD_CHANGED, ...',
    created_at      TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    created_ip      VARCHAR(64)  NULL,
    user_agent      VARCHAR(255) NULL,
    CONSTRAINT uk_refresh_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_refresh_tokens_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    INDEX idx_refresh_user (user_id),
    INDEX idx_refresh_family (family_id),
    INDEX idx_refresh_expires (expires_at)
);

CREATE TABLE login_otps (
    id                   BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id              BIGINT       NOT NULL,
    challenge_hash       CHAR(64)     NOT NULL COMMENT 'hash of the challenge id returned only to the password holder',
    otp_hash             CHAR(64)     NOT NULL COMMENT 'HMAC-SHA256(otp) keyed by OTP_SECRET',
    purpose              VARCHAR(32)  NOT NULL DEFAULT 'LOGIN_CHALLENGE',
    expires_at           TIMESTAMP(3) NOT NULL,
    used_at              TIMESTAMP(3) NULL,
    invalidated_at       TIMESTAMP(3) NULL,
    failed_attempts      INT          NOT NULL DEFAULT 0,
    last_sent_at         TIMESTAMP(3) NOT NULL,
    send_count           INT          NOT NULL DEFAULT 1,
    created_at           TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_login_otps_challenge UNIQUE (challenge_hash),
    CONSTRAINT fk_login_otps_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    INDEX idx_login_otp_user (user_id, purpose, used_at),
    INDEX idx_login_otp_expires (expires_at)
);

CREATE TABLE password_reset_tokens (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    token_hash  CHAR(64)     NOT NULL,
    user_id     BIGINT       NOT NULL,
    expires_at  TIMESTAMP(3) NOT NULL,
    used_at     TIMESTAMP(3) NULL,
    created_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_prt_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_prt_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    INDEX idx_prt_user (user_id),
    INDEX idx_prt_expires (expires_at)
);

CREATE TABLE email_verification_tokens (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    token_hash  CHAR(64)     NOT NULL,
    user_id     BIGINT       NOT NULL,
    expires_at  TIMESTAMP(3) NOT NULL,
    used_at     TIMESTAMP(3) NULL,
    created_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT uk_evt_token_hash UNIQUE (token_hash),
    CONSTRAINT fk_evt_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE CASCADE,
    INDEX idx_evt_user (user_id),
    INDEX idx_evt_expires (expires_at)
);

CREATE TABLE security_events (
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    user_id     BIGINT       NULL,
    event_type  VARCHAR(40)  NOT NULL,
    ip          VARCHAR(64)  NULL,
    user_agent  VARCHAR(255) NULL,
    metadata    VARCHAR(1000) NULL,
    created_at  TIMESTAMP(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- no FK on purpose: audit rows are written in their own transaction and must not wait on locks held on users
    INDEX idx_security_user_created (user_id, created_at),
    INDEX idx_security_type_created (event_type, created_at)
);

-- ===== platform tables (same DDL in every service) =====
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
