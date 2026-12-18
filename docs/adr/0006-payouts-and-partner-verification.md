# ADR-0006 — Partner payouts from a booking read model; encrypted partner verification

**Status:** Accepted (M4)

## Context
Payout read Booking's `bookings` table, recomputed a hard-coded 30 % commission on a different base than Booking,
ran the whole month in one transaction, marked payouts PAID without any transfer and could run on every instance at
once (FIN-05, BUS-11, ARC-02). KYC stored CCCD and bank numbers in plain text, logged the bank account, and took the
user id from the request body (SEC-04, SEC-16).

## Decision — payouts
* Renter keeps `booking_records`, a read model fed by `booking.confirmed|cancelled|completed`. Status only moves
  forward (CONFIRMED < CANCELLED/REFUND_PENDING < COMPLETED), so redelivered or reordered events are harmless.
* Eligibility keeps the original rule: `COMPLETED` and check-out at least `delay-days` (7) before today
  (Asia/Ho_Chi_Minh). Amounts are Booking's snapshot (`final_price`, `commission_amount`, `hotel_payout`); Renter never
  recomputes commission (invariant 9).
* One transaction per hotel: insert `hotel_payouts` (PENDING), then
  `INSERT INTO payout_lines … SELECT … WHERE NOT EXISTS(line)`. `payout_lines.booking_id` is the primary key, so a
  booking can be attached to one payout only (invariant 8). A collision rolls back only that hotel.
* The monthly job (02:00 on day 10, original schedule) takes a `DbLock` lease; ADMIN can also trigger a run.
* Transfers: states `PENDING → PROCESSING → PAID | FAILED`, `FAILED → PENDING` (retry keeps the same lines).
  `MANUAL` mode (default, production) leaves payouts PENDING for an operator who records the bank reference
  (`transfer_reference` is unique). `SIMULATED` marks them paid with `SIM-<id>` and is refused under `prod`.

## Decision — partner verification (KYC)
* The user id comes from the token. CCCD and bank account numbers are encrypted with AES-256-GCM (random 96-bit IV,
  `v1:` prefix for key rotation, key from `KYC_ENCRYPTION_KEY`); only the last four digits are stored in clear.
  The tax code (MST) is public registry data and stays in clear. Logs only ever contain `****1234`.
* The bank-account check runs outside any DB transaction (timeout 2 s, 3 attempts). If the provider is unavailable
  the request stays `MST_VALID` and an ADMIN decides it. No real provider is integrated: `MOCK` (original sandbox
  behaviour) is dev/test only; `MANUAL` is the production default.
* Each final result emits one `RENTER_VERIFICATION_RESULT` ops notification (idempotency key per verification and
  status) without any document number.

## Trade-offs / consequences
* The payout read model is eventually consistent: a booking completed seconds before the batch may be paid next month.
* Key rotation needs a re-encryption job (not built). Losing the key makes stored numbers unrecoverable by design.
* No real bank or VietQR integration; both are honest manual steps rather than simulated success in production.
