-- Refund audit trail (ADR-0011). One row per payment: the unique key makes recording a refund idempotent even when a
-- cancellation and a late callback race. The CHECKs make an over-refund impossible at the database level.
CREATE TABLE refunds (
    id                      BIGINT AUTO_INCREMENT PRIMARY KEY,
    payment_id              BIGINT         NOT NULL,
    booking_id              BIGINT         NOT NULL,
    paid_amount             DECIMAL(19, 2) NOT NULL,
    refund_percent          INT            NOT NULL,
    refund_amount           DECIMAL(19, 2) NOT NULL,
    retained_amount         DECIMAL(19, 2) NOT NULL,
    currency                CHAR(3)        NOT NULL DEFAULT 'VND',
    reason_code             VARCHAR(32)    NOT NULL,
    policy_rule             VARCHAR(64)    NOT NULL,
    minutes_before_check_in BIGINT         NULL,
    status                  VARCHAR(16)    NOT NULL,
    detail                  VARCHAR(255)   NULL,
    created_at              TIMESTAMP(3)   NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT fk_refunds_payment FOREIGN KEY (payment_id) REFERENCES payments (id),
    CONSTRAINT fk_refunds_booking FOREIGN KEY (booking_id) REFERENCES bookings (id),
    CONSTRAINT uk_refunds_payment UNIQUE (payment_id),
    CONSTRAINT chk_refunds_percent CHECK (refund_percent BETWEEN 0 AND 100),
    CONSTRAINT chk_refunds_amount CHECK (refund_amount >= 0 AND refund_amount <= paid_amount),
    CONSTRAINT chk_refunds_split CHECK (refund_amount + retained_amount = paid_amount),
    CONSTRAINT chk_refunds_reason CHECK (reason_code IN ('CUSTOMER_CANCELLATION', 'PAID_AFTER_EXPIRY', 'BOOKING_UNAVAILABLE')),
    CONSTRAINT chk_refunds_status CHECK (status IN ('PENDING', 'NOT_REFUNDABLE'))
);

CREATE INDEX idx_refunds_status ON refunds (status, created_at);
