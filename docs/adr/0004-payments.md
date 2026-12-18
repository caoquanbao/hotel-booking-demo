# ADR-0004 — Payment confirmation: signed callbacks, state machine, simulator

**Status:** Accepted (M3)

## Context
Anyone could confirm any booking: the public mock endpoint and the public callback trusted a `result` field and
defaulted to success (AUDIT SEC-01/02). Duplicate callbacks raced (BUS-08); a Renter outage rolled back a valid
payment because notification ran synchronously inside the callback transaction (BUS-03).

## Decision
* A `payments` row per booking (`order_id` unique) with states `PENDING → SUCCEEDED | FAILED | CANCELLED | EXPIRED`,
  `SUCCEEDED → REFUND_PENDING`. Every callback is stored in `payment_callbacks` (own transaction, without the signature).
* Callback pipeline: **signature** (VNPay HMAC-SHA512 over sorted URL-encoded params; MoMo HMAC-SHA256 over the
  documented field string; constant-time compare) → **known order** → **amount equals the booking amount** → state
  machine under row locks. Duplicates are no-ops (`02` for VNPay). Money that arrives after expiry/cancellation is
  recorded as `REFUND_PENDING` + `payment.refund_required`; the booking is never revived.
* Downstream effects (Renter owner notice, payout read model, e-mails) are outbox events in the same transaction —
  they cannot roll the payment back (invariant 6).
* `payment.mode=MOCK` replaces only the *pay URL* with a local simulator (`/api/mock-payments`, profiles dev/test only).
  The simulator builds a notification **signed with the configured secret** and feeds it through the same pipeline,
  so it cannot bypass a check. Under `prod` the app refuses to start with MOCK or missing credentials.
* Pay URLs that need a provider call (MoMo create) are produced after the booking transaction commits; if the
  provider is down the booking stays `PENDING_PAYMENT` and `POST /bookings/{id}/payment-session` retries.

## Trade-offs
* Real VNPay/MoMo contracts are implemented from their public v2.1.0 / v2 specs and verified against independently
  computed HMAC vectors, but never exercised against the providers (no merchant credentials). Refunds are flagged,
  not executed (provider refund APIs are out of scope).
