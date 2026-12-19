# ADR-0011 — Configurable refund policy with an audit table in Booking

**Status:** Accepted (M11, owner decision 2026-12-19)

## Context
Cancelling a paid booking marked the payment `REFUND_PENDING` and assumed a full refund. The original code had no
refund rule at all. The owner set a **demo** policy (not a rule for every hotel) and asked for it to be configurable,
to live in one place, to be idempotent and audited, never to refund more than was paid and never to create a wrong payout.

## Decision
* **One place.** `RefundPolicy` + `RefundPolicyProperties` (`booking.refund-policy.*`) in Booking_Service. Booking owns
  payments, so no other service computes refunds; Renter and Notification only see the result.
* **Demo default.** Hours before check-in are measured to *check-in date + `check-in-time` (14:00)* in `booking.zone`
  (Asia/Ho_Chi_Minh): ≥ 48h → 100 %, 24 to < 48h → 50 %, < 24h or after check-in → `default-percent` (0 %).
  Money received for a booking that can no longer be provided (expired hold, cancelled/failed order) →
  `unfulfilled-percent` (100 %). Tiers are a list; the largest satisfied `min-hours-before` wins.
* **Amounts.** `refund = paid × percent / 100`, rounded **down** to the payment's scale; `retained = paid − refund`.
  The `refunds` table enforces `0 ≤ refund ≤ paid` and `refund + retained = paid` with CHECK constraints.
* **Idempotency.** The decision is written in the same transaction as the state transition that causes it (CONFIRMED →
  CANCELLED, or the late-callback `REFUND_PENDING` transition). Both transitions are conditional, and `refunds.payment_id`
  is unique, so racing cancels and replayed callbacks produce exactly one row. Tested with 10 cancels + 40 callbacks in
  parallel and with 100 late callbacks.
* **Audit trail.** Each row stores paid amount, percent, refund, retained, reason (`CUSTOMER_CANCELLATION`,
  `PAID_AFTER_EXPIRY`, `BOOKING_UNAVAILABLE`), the rule that matched (`>=24h:50%`), minutes before check-in, status
  (`PENDING` or `NOT_REFUNDABLE`) and time. A 0 % cancellation is recorded too, and its payment stays `SUCCEEDED`.
  Visible at `GET /api/customer/bookings/{id}/refund` (owner) and `GET /api/admin/refunds?status=` (ADMIN).
* **Money movement** stays manual: `payment.refund_required` (outbox) carries the refund amount and a `REFUND_REQUIRED`
  ops alert goes out. There is no provider refund API in scope.
* **Payout.** A cancelled booking never reaches `COMPLETED`, so Renter never receives `booking.completed` for it and no
  payout line is created. The retained part stays with the platform; sharing it with the hotel (a cancellation fee
  payout) is a business decision that has not been made, so it is not invented.
* **Cancellation window.** A `CONFIRMED` booking can be cancelled until its check-out date (the policy explicitly
  covers "after check-in" with 0 %). Ended stays cannot be cancelled. This replaces the M3 rule "only before the
  check-in date", which existed only because the refund was assumed to be 100 %.

## Alternatives considered
* *Policy per hotel in the catalog* — the right long-term model, but no hotel-level policy data exists and the owner
  asked for one demo policy. The `RefundPolicy` interface is the seam for it.
* *Refund state on the payment row only* — loses the computed amount and the rule; no audit trail. Rejected.
* *Automatic provider refunds* — no sandbox credentials or contract. Out of scope.

## Consequences
* Changing the policy is a configuration change; existing rows keep the rule they were decided with.
* Operators must process `refunds` with status `PENDING` (runbook: alert + admin list).
