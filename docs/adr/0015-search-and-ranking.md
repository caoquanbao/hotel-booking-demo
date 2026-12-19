# ADR-0015 — Search as one aggregate query; ranking formula kept

**Status:** Accepted (written in M15; implementation in M3, M8 and M13)

## Context
The original search issued `1 + H + 3·R` queries per request and ranked candidates one at a time. An earlier audit claimed
that this ordering was wrong because the scores were "not normalised across the candidate set". Restrictions such as
stop-sell and min-stay were stored but never enforced.

## Problem
How can search be made efficient and correct without changing the ranking that users see?

## Considered alternatives
* Keep the per-candidate queries and add caching: does not fix the query count or the missing restrictions.
* Re-rank with set-relative normalisation (min/max over the result set): this changes the business ranking and makes a
  hotel's score depend on the other hotels returned.
* **One aggregate SQL statement per search inside Booking's database, followed by the original formula** (chosen).

## Decision
* `SearchService` runs one statement. A LATERAL aggregate over `room_inventory` for `[checkIn, checkOut]` returns, per
  room type, the minimum free rooms, stop-sell, closed-to-arrival, closed-to-departure, min-stay and max-stay, plus the
  rating and booking count. The city filter stays `location LIKE '%city%'`, as in the original API, so it
  cannot use an index. (The functional index on `LOWER(location)` added in M13 belongs to Renter's auction query, not to
  search.)
* `OrganicRanking` keeps the original formulas and weights (trust 0.4 …). Each factor is normalised **absolutely**
  (rating/5, log10(bookings+1)/4, exp(−0.3·km), a Gaussian price match), so scoring candidates one at a time already
  gives the correct order. The audit claim was checked and not confirmed (AUDIT BUS-15).
* All candidates are scored and sorted, and then paged (default 50, maximum 100). Sponsored results come from Renter's
  auction (`/ads/auction/run`) and are never mixed into the organic order on the server.

## Trade-offs
* Cost grows with the size of the city, because every candidate in it is scored before paging (ARC-16). Measured: 17.8
  req/s at 10k room types in one city, 129 req/s at 1k (BENCHMARK.md). An availability read model or ranking in SQL
  would remove this, but it is not justified at the current scale.
* Ranking weights are configuration (`RankingWeights`). Changing them changes results for all users.

## Consequences
* Tests: `searchIsPublicReportsAvailabilityAndRanksByRating` and `stopSellAndRestrictionsAreEnforcedBySearchAndBooking`.
  The second test passed on both the old and the new query, which is how M13 checked that the query rewrite kept the
  same results.
