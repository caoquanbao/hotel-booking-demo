# ADR-0005 — Ads: database wallet with ledger, server-side GSP auction, single-use impressions

**Status:** Accepted (M4)

## Context
The old ads module deducted money in Redis before the database transaction (Redis and DB could diverge, float
arithmetic, no ledger), let the client choose the click price, trusted a client-supplied trust score, priced every
winner at the 1 000 VND floor because the GSP price was computed in normalised units, and had no ownership checks
(AUDIT FIN-01..04, SEC-04, SEC-08).

## Decision
* **Wallet source of truth = MySQL.** `campaign_wallets.balance` with `CHECK (balance >= 0)`. A charge is one
  conditional `UPDATE … SET balance = balance - ? WHERE campaign_id = ? AND balance >= ?` plus one `wallet_ledger`
  row with a unique `reference` (`fund:campaign:<id>`, `click:<impressionId>`) in the same transaction. Redis was
  removed from Renter entirely.
* **Auction is computed from server data only.** Candidates are active, in-window campaigns of hotels in the requested
  city (hotel read model) whose wallet can pay the floor. Ranking keeps the original model
  `adRank = sigmoid(k·(bid − medianBid)) × quality` (k = 0.002, median = city p50 or 3 000), but quality is
  `clamp(rating/5, 0.1, 1)` from Booking's weighted rating (`catalog.hotel.rating_updated`); an unrated hotel gets a
  neutral 3.0. The client's `trustScore` is accepted and ignored. One ad per hotel (original diversity rule).
* **GSP in money.** The winner pays the smallest bid that keeps its adRank ≥ the next ad's adRank (inverse sigmoid),
  rounded up to whole VND and clamped to `[floor, own effective bid]`; the last slot pays the floor. A campaign whose
  balance is below its bid competes with `min(bid, balance)`, so it is never priced above what it can pay.
* **Impressions are tokens.** Every served slot is an `ad_impressions` row (price fixed by the auction, 30 min TTL).
  `POST /ads/click {impressionId}` wins the impression with `UPDATE … WHERE clicked_at IS NULL AND expires_at > now`;
  only the winner charges. Replays return `duplicate=true` and charge nothing; expired → 410, unknown → 404. If the
  balance dropped since the auction the click is logged with `charged=false`.
* **Ownership.** Only the hotel's owner (from the hotel read model) or an ADMIN can create, pause or inspect a
  campaign; statistics aggregation is ADMIN-only; auction and click stay public (anonymous visitors see and click ads).
* The 50 ms `CompletableFuture` timeout and `parallelStream` were removed: the auction is one indexed query plus
  inserts and runs on the request thread.

## Alternatives considered
* *Redis as the balance with async DB sync* — fastest, but needs reconciliation and loses money on crash; rejected
  (correctness first, measured load does not require it).
* *Charge at auction time (CPM)* — changes the business model (original is pay-per-click); rejected.
* *Reserve budget per impression* — exact, but locks budget for every impression that is never clicked; rejected.

## Trade-offs / consequences
* Every click is a row lock on the wallet; contention is per campaign, which is acceptable for CPC volumes. M8
  measures it.
* Click fraud is limited, not solved: an attacker can request auctions and click the tokens, draining a competitor's
  budget at auction prices. Mitigation belongs to the gateway (rate limit per IP) and later to fraud analytics.
* `dailyBudget` keeps its current meaning (one-off funding at creation, never reset); a daily reset is an open
  question for the owner and would be an extra `FUND` ledger entry per day.
