# ADR-0001 — Database per service, events for cross-service data

## Context
All three Spring services used one MySQL schema `hotel_booking`. Each ran its own `schema.sql`
(`CREATE TABLE IF NOT EXISTS`) at startup; the three files disagree (e.g. Renter's `hotels` has
`external_hotel_id`, Booking's does not), so the first service to start decides the shape of shared tables
(AUDIT ARC-01, runtime-verified). Booking reads Auth's `users`; Renter reads Booking's `bookings` (ARC-02).

## Problem
Shared tables couple deployments and schema changes, make ownership of invariants unclear (two inventory
tables, two commission formulas) and let any service corrupt another service's data.

## Considered alternatives
1. **Keep one schema, assign table owners by convention.** Cheapest; does not stop accidental coupling, still one blast radius.
2. **Modular monolith with one DB.** Honest option for a team of this size (see INTERVIEW_GUIDE), but the task requires keeping four services.
3. **Database per service + synchronous API lookups.** Clear ownership, but runtime coupling: search or payout would fail when the owner is down.
4. **Database per service + event-carried state (read models).** Clear ownership and runtime independence; eventual consistency.

## Decision
Option 4. Locally a single MySQL instance hosts `auth_db`, `booking_db`, `renter_db`, each with its own user
granted privileges only on its own database. Each service runs Flyway on its own DB. Cross-service data:

| Consumer | Needs | Source event |
|----------|-------|--------------|
| Booking | reviewer profile (account age) | `auth.user.registered` (+ lazy creation from JWT claims) |
| Booking | partner allotment changes | `renter.inventory.allotment-changed` |
| Renter | completed/cancelled bookings with commission snapshot (payout) | `booking.completed`, `booking.cancelled`, `booking.refunded` |
| Renter | new paid booking (owner notification) | `booking.confirmed` |
| Renter | hotel rating (auction quality score) | `booking.hotel.rating-updated` |
| Notification | everything to send | `notification.requested` |

Booking owns the hotel catalogue and the **authoritative bookable inventory**; Renter owns the partner/owner
relationship (`hotel_partners.owner_user_id`) and the partner inventory feed, which it forwards as events.

## Trade-offs
* Read models are eventually consistent (seconds). Payout and owner notifications tolerate this.
* More moving parts: outbox relay, consumers, processed-event tables.
* Hotel ownership lives in Renter while the catalogue lives in Booking; hotel ids are the shared key.

## Consequences
* Old foreign keys to `users`/`bookings` across services are removed; ids become plain references.
* A one-off migration script for an existing shared `hotel_booking` database is provided separately (Flyway V1 targets empty databases).
