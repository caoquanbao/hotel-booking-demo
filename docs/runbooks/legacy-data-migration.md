# Migrating data from the original shared schema

**Status: plan only. No automated migration exists and none was tested** (ACCEPTANCE_MATRIX `P3-MIG-LEGACY`).

## Why there is no single "old schema" to migrate from

The original services each ran their own `schema.sql` (`CREATE TABLE IF NOT EXISTS`) against **one** database. The files
disagree: Auth, Booking and Renter each defined `users`, `hotels`, `room_types`, `room_inventory` and `bookings`
differently. Renter also had `room_inventory_daily` with `sold_inventory`, while Booking used `room_inventory.available_rooms`.
Whichever service started first decided the real table shape, so the starting schema depends on startup order. The only
data the repository ever created was demo seed data. There are no production users. For these reasons we chose not to
write and test a generic migrator, and to record this plan instead. If a real legacy database exists, its actual DDL
(`SHOW CREATE TABLE`) must be captured first. The mapping below then has to be checked against that DDL.

## Target ownership and mapping

| Legacy table (shared DB) | Target | Transform |
|---|---|---|
| `users` | `auth_db.users` | `password` → `password_hash` (BCrypt hashes are kept as is). Keep `token_version`, lock and OTP columns. Reviewer counters (`total_bookings`, `verified_stays`, `review_count`, …) → `booking_db.reviewer_profiles` keyed by the same id |
| `refresh_tokens`, `password_reset_tokens`, `email_verification_tokens`, `login_otps` | none | **Do not migrate.** Old tokens were stored with weaker guarantees. Users log in again. |
| `security_events` | `auth_db.security_events` | copy |
| `hotels`, `room_types` | `booking_db` | Copy, keeping the ids. `owner_user_id` must reference an Auth user id |
| `room_inventory` (`date`, `available_rooms`) or `room_inventory_daily` (`total_inventory`, `sold_inventory`, restrictions) | `booking_db.room_inventory` | `total_rooms` = total inventory. `reserved_rooms` = rooms held by `PENDING_PAYMENT`/`CONFIRMED` bookings for that night, **recomputed from bookings** and not copied. Reject rows where reserved > total. `rate_plan_id` collapses: Booking has no rate plans |
| `bookings` | `booking_db.bookings` + `payments` | `PAID` → `CONFIRMED`. `nights` = `check_out - check_in`. Null price columns are recomputed with the current pricing rules and flagged. `payment_provider`/`payment_order_id`/`paid_at` → one `payments` row (`SUCCEEDED` when paid). A `PENDING_PAYMENT` booking older than the hold → `EXPIRED` |
| `reviews`, `hotel_rating_summary` | `booking_db` | Copy the reviews, then recompute the summary from them |
| `campaigns`, `campaign_wallet` | `renter_db.campaigns`, `campaign_wallets` | `DOUBLE` balances → `DECIMAL(19,2)`, rounded down. Write one `wallet_ledger` row per wallet (`FUND`, reference `migration:campaign:<id>`) so that the ledger reconciles. The Redis balance is discarded |
| `ads_click_log`, `ads_auction_stats` | `renter_db` | Copy for history. Old clicks have no impression, so leave `impression_id` empty or synthesise one |
| `hotel_payouts`, `payout_bookings` | `renter_db.hotel_payouts`, `payout_lines` | One line per booking. Drop duplicates (the old code could pay a booking twice) and report them for manual review |
| `renter_verifications` | `renter_db.renter_verifications` | Encrypt CCCD and bank account with the KYC key during the copy, and never log them |
| `owner_notifications` | `renter_db.owner_notifications` | copy |
| — | Renter read models (`hotels`, `booking_records`) | Do not copy. Rebuild them by publishing `catalog.hotel.upserted` / `booking.*` events from Booking (or a one-off SQL load from the migrated Booking data) |

## Procedure (when a real legacy database exists)

1. Take a full backup of the legacy database (`backup-restore.md`). Work on a copy, never on the original.
2. Start the new stack against empty schemas, so that Flyway creates V1…Vn.
3. Run the per-table `INSERT … SELECT` scripts from the copied legacy schema into the new schemas, in this order: Auth,
   then Booking, then Renter.
4. Run the checks:
   * Row counts per table.
   * `reserved_rooms` ≤ `total_rooms` everywhere.
   * Every wallet balance = sum of its ledger rows.
   * One payout line per booking.
   * No booking without a hotel or room type.
5. Rebuild the Renter read models, and compare `booking_records` with `bookings`.
6. Rehearse the whole procedure on a copy, compare the results, then schedule the cut-over with writes stopped.
