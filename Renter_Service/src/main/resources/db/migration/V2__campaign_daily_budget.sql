-- Daily budget (owner decision 2026-12-19): a campaign may spend at most daily_budget per business day (zone
-- renter.zone, default Asia/Ho_Chi_Minh); unused budget does not roll over. total_budget is the prepaid amount the
-- wallet was funded with and caps the whole campaign (the wallet balance cannot go negative).
ALTER TABLE campaigns ADD COLUMN total_budget DECIMAL(19,2) NULL AFTER daily_budget;
-- existing campaigns were funded with their daily budget once (original rule), so that is their total budget
UPDATE campaigns SET total_budget = daily_budget WHERE total_budget IS NULL;
ALTER TABLE campaigns MODIFY total_budget DECIMAL(19,2) NOT NULL;
ALTER TABLE campaigns ADD CONSTRAINT chk_campaign_total_budget CHECK (total_budget >= daily_budget);

-- One row per campaign and business day. A new day is a new row, so the "reset" needs no job: there is nothing to
-- race at midnight, nothing to repeat after a restart, and several instances cannot reset twice.
CREATE TABLE campaign_daily_spend (
    campaign_id  BIGINT        NOT NULL,
    spend_date   DATE          NOT NULL,
    spent        DECIMAL(19,2) NOT NULL DEFAULT 0,
    updated_at   TIMESTAMP(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3) ON UPDATE CURRENT_TIMESTAMP(3),
    PRIMARY KEY (campaign_id, spend_date),
    CONSTRAINT fk_daily_spend_campaign FOREIGN KEY (campaign_id) REFERENCES campaigns (id),
    CONSTRAINT chk_daily_spend_non_negative CHECK (spent >= 0)
);
