# ADR-0012 — Campaign daily budget as one row per business day

**Status:** Accepted (M11, owner decision 2026-12-19)

## Context
`dailyBudget` was the campaign's prepaid wallet and never reset. The owner decided that it resets every day in a
configurable time zone (default Asia/Ho_Chi_Minh), unused budget does not roll over, and the total campaign budget must
still hold, with races at midnight, several instances and restarts covered.

## Decision
* **No reset job.** `campaign_daily_spend(campaign_id, spend_date, spent)` holds one row per campaign and business day.
  The business day is `LocalDate.now(clock in renter.zone)`. A new day simply means a new row, so there is nothing to
  reset, nothing to miss after a restart and nothing two instances can both do.
* **Total budget** (`campaigns.total_budget`, optional in the API, defaults to the daily budget, which keeps the old
  prepaid behaviour) funds the wallet. The wallet's conditional `balance >= amount` update still enforces it.
* **Charge.** In one transaction a click: locks the wallet row (`SELECT … FOR UPDATE`, so all charges of a campaign are
  serialised across instances), creates the day row if missing, adds the amount only if `spent + amount <= daily_budget`,
  debits the wallet and writes one ledger row. Taking the wallet lock first was required: without it, `INSERT IGNORE`
  followed by `UPDATE` on a fresh day row deadlocked under concurrent clicks (found by the tests).
* **Auction** only considers campaigns whose remaining daily budget covers the floor and caps the effective bid at
  `min(bid, balance, daily remaining)`. Impressions are free (pay per click), so a click can still be refused with
  `DAILY_BUDGET_EXHAUSTED` or `INSUFFICIENT_BALANCE`; it is logged but not charged.
* **Time** comes from an injected `Clock`, so tests can move across local midnight.

## Alternatives considered
* *Scheduled midnight reset of a `spent_today` column* — races with clicks at midnight, double resets with several
  instances, a missed reset after downtime. Rejected.
* *Redis counters with TTL* — a second source of truth for money. Rejected (ADR-0005: the DB row is the truth).

## Consequences
* One small row per active campaign and day; old rows can be archived later.
* Tests: `DailyBudgetTest` (no rollover over three days, total cap, clicks racing across midnight),
  `AdsIntegrationTest.concurrentClicksNeverOverdrawTheWallet`.
