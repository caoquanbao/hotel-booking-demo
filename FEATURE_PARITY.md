# FEATURE PARITY — original code vs refactored code

Baseline: the original repository at commit `48a0876` (the `main` branch before `refactor/production-grade`).
Compared on 2026-12-19 against branch `refactor/production-grade` (M14 + M15). Every original controller mapping and
every original service class was listed and matched to current code. Test names are JUnit / Jest test names that pass
on this branch (see ACCEPTANCE_MATRIX.md for the commands).

Status words:

- **Kept**: same behaviour, same or compatible endpoint.
- **Improved**: same feature, behaviour corrected or hardened; the change is recorded in PROGRESS.md "Decisions" or AUDIT.md.
- **Replaced**: the feature still exists, delivered by a different mechanism or endpoint.
- **Removed**: the endpoint is gone on purpose; the reason is given.
- **Incomplete**: the feature exists but part of it is not done or not verifiable here.

## 1. Endpoints

### Auth Service (8080)

| Original endpoint | Current | Status | Notes / evidence |
|---|---|---|---|
| `POST /api/auth/login` | same | Improved | Persisted failure counters, 15 min lock after 5 failures, OTP step-up, Redis rate limit per e-mail. `passwordFailuresArePersistedAndLockTheAccount`, `loginIsRateLimitedPerEmail` |
| `POST /api/auth/verify-otp` | same | Improved | OTP hashed per user, bound to the login challenge, single use. `correctOtpCompletesStepUpOnce`, `otpChallengeIsBoundToTheUser` |
| `POST /api/auth/resend-otp` | same | Improved | Cooldown + rate limit. `otpFailuresArePersistedAndTriggerCooldown` |
| `POST /api/auth/refresh` | same | Improved | Rotation, reuse detection revokes the family, concurrent refresh succeeds once. `refreshRotatesAndReuseRevokesTheFamily`, `concurrentRefreshWithTheSameTokenSucceedsOnce` |
| `POST /api/auth/logout` | same | Improved | Needs the caller's token; cannot log out another user by e-mail (SEC finding). `logoutRequiresAuthenticationAndCannotRevokeAnotherUsersSession` |
| `POST /api/auth/forgot-password` | same | Improved | Silent for unknown e-mails, token single use, e-mail via outbox. `passwordResetIsSilentForUnknownEmailAndSingleUse` |
| `POST /api/auth/reset-password` | same | Improved | as above; revokes existing sessions |
| `GET /api/auth/verify-email` | same | Kept | `registerVerifyEmailThenLogin` |
| `POST /api/users/change-password` | same | Improved | Revokes access and refresh tokens. `passwordChangeRevokesExistingAccessAndRefreshTokens` |
| (registration existed in code, not exposed — AUDIT SEC-15) | `POST /api/auth/register` | Improved | The original service method `registerAndSendVerifyLink` is now reachable. `registerVerifyEmailThenLogin`, `duplicateAndWeakPasswordsAreRejected` |
| Google OAuth2 login (`/oauth2/authorization/google`, success handler issuing tokens) | same start URL under the optional `google` profile + `POST /api/auth/oauth2/exchange` (one-time code → tokens) | Improved / **Incomplete** | Tokens are no longer put in the redirect URL. Links to an existing account only when Google says `email_verified=true`. Not tested end to end: needs real Google client credentials (BLOCKED, see ACCEPTANCE_MATRIX `P7-OAUTH`) |
| — | `GET /api/users/me`, `GET /.well-known/jwks.json`, `POST /api/auth/oauth2/token` (client credentials for services) | New | RS256/JWKS and service tokens (ADR-0010). `accessTokenHasExpectedClaimsAndJwksIsPublished`, `clientCredentialsGrant` |
| Sample `Order` / `Inventory` controllers and entities in Auth | — | Removed | Template code with no caller and no business meaning (AUDIT ARC findings, M1) |

### Booking Service (8081)

| Original endpoint | Current | Status | Notes / evidence |
|---|---|---|---|
| `POST /api/customer/hotels/search` | same | Improved | One set-based query instead of N+1, pagination, restrictions enforced, all candidates scored and sorted before paging. `searchIsPublicReportsAvailabilityAndRanksByRating`, `stopSellAndRestrictionsAreEnforcedBySearchAndBooking`; BENCHMARK.md |
| `POST /api/customer/bookings` | same | Improved | Atomic multi-night reservation, validation, idempotency key, room type must belong to hotel, 15 min hold. `partialAvailabilityReservesNothing`, `invalidRequestsAreRejectedWithoutTouchingInventory`, `scenarioE_…`, `oneThousandRequestsCompeteForTenRooms` |
| `GET /api/customer/bookings` | same | Improved | Returns only the caller's bookings. `customerSeesOnlyOwnBookings` |
| `POST /api/customer/bookings/{id}/cancel` | same | Improved | Conditional state change, inventory released once, refund decided by the configurable policy. `cancelPendingAndConfirmedBookings`, `scenarioC_concurrentCancelsReleaseOnce`, `cancellationTiersFollowTheConfiguredDemoPolicy` |
| (payment URL was returned by booking creation) | `POST /api/customer/bookings/{id}/payment-session` | Improved | A new payment session for an unpaid hold; amount always from the booking |
| `POST /api/customer/reviews` | same | Improved | Verified stay check, spam penalty with Unicode tokens, atomic rating aggregate. `reviewsUpdateTheWeightedRatingAtomically`, `verifiedStayAndDuplicateTextPenalty` |
| `GET /api/mock-payments/{gw}/{orderId}/pay`, `GET /…/return` | same | Kept (dev/test only) | `mockGatewayIsDevAndTestOnlyAndProdGuardRefusesIt` |
| `GET/POST /api/mock-payments/{gw}/{orderId}/callback` (client could mark any order paid) | `POST /api/mock-payments/{gw}/{orderId}/complete` (dev/test only, produces a correctly signed provider callback) | Replaced | AUDIT SEC-01 (P0). The real callback path below is the only way to confirm a payment |
| `GET/POST /api/payments/callback` | same, plus `GET /api/payments/vnpay/ipn` and `POST /api/payments/momo/ipn` | Improved | HMAC signature per provider contract, amount/currency/order checks, idempotent. `forgedOrTamperedCallbacksChangeNothing`, `signedCallbackWithWrongAmountIsRejected`, `oneHundredDuplicateCallbacksConfirmOnceAndMixedResultsCannotUndoIt` |
| Renter `POST /api/v1/partners/inventory/sync` | Booking `POST /api/v1/partners/inventory/sync` (same path through the gateway) | Replaced | Inventory has one owner: Booking (ADR-0003). `ownerSyncsInventoryAndOthersCannot`, `syncIsIdempotentAndCannotGoBelowReservedRooms` |
| — | `GET /api/customer/bookings/{id}/refund`, `GET /api/admin/refunds` | New | Refund audit trail (ADR-0011). `operatorsSeeTheRefundQueue` |

### Renter Service (8082)

| Original endpoint | Current | Status | Notes / evidence |
|---|---|---|---|
| `POST /ads/campaigns` | same | Improved | Owner must own the hotel; money in BigDecimal; wallet funded with a ledger row; optional `totalBudget`. `ownerCreatesFundedCampaignAndOthersCannotTouchIt`, `campaignWithoutTotalBudgetKeepsTheOriginalPrepaidRule` |
| `POST /ads/campaigns/{id}/pause` | same | Improved | Ownership check (same test) |
| `GET /ads/campaigns/active` | same | Improved | Returns the caller's campaigns (ADMIN: all) instead of every advertiser's bids (PROGRESS decision) |
| `POST /ads/auction/run` | same | Improved | GSP kept; prices computed server-side; quality from server-side rating; bounded by the daily remaining budget; no `supplyAsync`/`parallelStream`. `auctionRanksByBidAndServerSideRatingAndPricesInMoney`, `gspPriceIsTheSmallestBidThatKeepsThePosition`, `priceIsClampedBetweenFloorAndOwnBid` |
| `POST /ads/click` (client sent the price) | same, body is the impression token | Improved | Charged once at the auction price, never above balance or daily budget. `clickChargesTheAuctionPriceExactlyOnce`, `concurrentClicksNeverOverdrawTheWallet`, `dailyBudgetResetsAtLocalMidnightWithoutRolloverAndTotalBudgetCapsTheCampaign` |
| `GET /ads/bid-suggestion` | same | Kept | covered by `AdsIntegrationTest` setup; formula unchanged |
| `POST /ads/analytics/aggregate` | same | Improved | City scoped, ADMIN only. `statisticsAreCityScopedAndAdminOnly` |
| `POST /renter/verify` | same | Improved | KYC numbers encrypted, validators, bank outage keeps the request. `verifiedPartnerIsStoredEncryptedForTheTokenUser`, `invalidDocumentsAreRejectedWithReason`, `bankOutageKeepsTheRequestForReviewAndNeverLogsTheNumber` |
| `GET /renter/notifications` | same + `POST /renter/notifications/{id}/read` | Improved | Built from booking events (read model). `catalogAndBookingEventsArriveThroughRabbitMq` |
| `POST /internal/renter/booking-notification` (Booking called it over HTTP inside its transaction) | RabbitMQ events `booking.confirmed` / `booking.cancelled` / `booking.completed` consumed by Renter | Replaced | ADR-0007; a Renter outage no longer rolls back a booking. `readModelsAreIdempotentAndOrderTolerant`, resilience R3 |
| Payout scheduler (no endpoint) | job + `GET /renter/payouts[/{id}]`, `POST /api/admin/payouts/run`, `…/{id}/mark-paid`, `…/mark-failed`, `…/retry` | Improved | Explicit lifecycle and operator actions. `payoutUsesBookingSnapshotAndPaysEachBookingOnce`, `operatorRecordsManualTransfersWithValidTransitions` |
| — | `GET /renter/verify`, `POST /api/admin/renter-verifications/{id}/decision`, `GET /ads/campaigns/{id}/wallet` | New | status of own KYC, admin decision when no bank provider, wallet + ledger view |

### Notification Service (3004)

| Original endpoint | Current | Status | Notes / evidence |
|---|---|---|---|
| `GET /health` | same + `/health/live`, `/health/ready` | Improved | readiness checks Redis and RabbitMQ |
| `POST /api/notifications/send` (no authentication) | same, requires a service token (RS256, audience `notification-service`) | Improved | AUDIT P0. Node tests `jwt-verifier.test.js`, `http-api.test.js`; main traffic now arrives via RabbitMQ |
| — | `GET /metrics` | New | prom-client (M14) |

### Gateway (new, 8000)

All public paths above are routed through Spring Cloud Gateway; `/internal/**` and actuator paths are not routed
(the mock-payment controller only exists in the `dev`/`test` profiles, so the route returns 404 elsewhere). `/fallback/{service}` is the circuit-breaker fallback. `GatewayIntegrationTest`,
`GatewayCircuitBreakerTest`.

## 2. Business behaviour

| Area | Original behaviour | Current behaviour | Status | Evidence |
|---|---|---|---|---|
| Google OAuth | Spring OAuth2 client, tokens in redirect | Optional `google` profile, one-time code exchange, link only verified e-mails | Improved / Incomplete (no credentials to test) | code review; `GoogleLoginService` |
| OTP | sent before the password was checked; counters rolled back on failure | password first, then OTP step-up; persisted counters; cooldown; never logged | Improved | `otpFailuresArePersistedAndTriggerCooldown`, `secretsAreNotLogged` |
| Refresh token | stored, no rotation safety | rotation, reuse detection, concurrency-safe, revocation on logout/password change | Improved | Auth tests listed above |
| Review | verified stay + spam penalties + weighted rating | same rules; Unicode tokenisation; atomic aggregate; reviewer counters maintained | Kept / Improved | `verifiedStayAndDuplicateTextPenalty`, `reviewsUpdateTheWeightedRatingAtomically` |
| Trust score | `TrustScoreService` (reviewer history) + `FraudDetectionService` penalties ×0.3/×0.2/×0.1 | same classes and factors in `booking.review`; reviewer profile built from `user.registered` events | Kept | `verifiedStayAndDuplicateTextPenalty`, `userRegisteredEventBuildsReviewerProfileIdempotently` |
| Ranking | `RankingServiceImpl` (weights trust 0.4 …), ranked candidate by candidate; duplicated in Renter | same formula and weights in `OrganicRanking` (absolute normalisation, so per-candidate scoring orders correctly, AUDIT BUS-15); all candidates scored then sorted and paged; Renter copy removed | Kept / Improved | `searchIsPublicReportsAvailabilityAndRanksByRating` |
| Promotion / discount | `DiscountEngine`, promotions, order tiers | same classes and rules in `booking.pricing`; applied server-side only | Kept | `pricingKeepsTheOriginalRules` |
| Inventory | read-check-write, could go negative, partial nights, two owners | one owner (Booking), one conditional UPDATE for all nights, DB CHECK, partner sync idempotent | Improved | ConcurrencyTest A, `rangeWithOneNightShortReservesNothing`, `multiRoomMultiNightBookingsNeverOversellAnyNight` |
| Booking | PENDING_PAYMENT → PAID/CANCELLED, never expired, never completed | state machine with EXPIRED, PAYMENT_FAILED, COMPLETED, REFUND_PENDING; 15 min hold; completion job | Improved | `expiredHoldReleasesRoomsAndLatePaymentNeedsRefund`, `completedStaysAreMarkedForPayout`, scenario D |
| Payment | client could confirm; no signature; no idempotency | signed callbacks, amount checks, once-only confirmation, late payment → refund record | Improved | Booking payment tests, scenario B |
| Refund | none (cancel only) | configurable demo policy, refunds audit table, never above paid amount; payout excluded | New (owner decision 2026-12-19) / Incomplete: no provider refund API | `RefundIntegrationTest` (6), `RefundPolicyUnitTest` (5) |
| Auction | GSP, client-supplied click price, `supplyAsync`/`parallelStream` | GSP kept, server-side price, one ad per hotel, floor 1 000 VND, daily budget bound | Improved | `AdsIntegrationTest`, `UnitRulesTest` (Renter) |
| Campaign | daily budget stored, Redis deduction before DB | `dailyBudget` resets per business day (Asia/Ho_Chi_Minh), optional `totalBudget` | Improved (owner decision) | `DailyBudgetTest` (3), resilience R5 |
| Wallet | Redis balance decremented before DB commit, double values | MySQL ledger is the source of truth, BigDecimal, unique reference per change; Redis no longer holds money | Improved | `concurrentClicksNeverOverdrawTheWallet` |
| Commission | hard-coded in several places | one rate in Booking pricing, snapshotted on the booking, reused by payout | Improved | `pricingKeepsTheOriginalRules`, `payoutUsesBookingSnapshotAndPaysEachBookingOnce` |
| Payout | scheduler over COMPLETED bookings ≥7 days, could duplicate | same eligibility; unique line per booking; DB lock; manual transfer states | Improved | `payoutUsesBookingSnapshotAndPaysEachBookingOnce` (4 concurrent runs) |
| Notification | HTTP calls inside transactions, 9 types | outbox → RabbitMQ → Node consumer, idempotent, retry + DLQ; the 9 types kept + `LOGIN_OTP`, `REFUND_REQUIRED` | Kept / Improved | Node tests (37), failure injection F1/F2 |
| Partner verification (KYC) | stored numbers in clear, logged them | encrypted, never logged, admin decision when no bank provider | Improved | `KycIntegrationTest` (3) |
| Ads analytics | aggregate over all data | city scoped, admin only | Improved | `statisticsAreCityScopedAndAdminOnly` |

## 3. Removed code and why nothing was lost

| Removed | Why | Where the behaviour lives now |
|---|---|---|
| Auth sample `Order`/`Inventory` code | template code, unused | — (no business meaning) |
| Second `@SpringBootApplication` in Booking | duplicate entry point | `BookingApplication` |
| Renter `RankingServiceImpl`, `RankingService`, DTO copies | duplicate of Booking's ranking, unused by the auction | Booking `OrganicRanking` |
| Renter `InventoryService` | inventory had two owners | Booking `PartnerInventorySyncService` |
| Booking `BookingNotificationService` HTTP client, Renter `/internal/renter/booking-notification` | synchronous call inside the booking transaction | outbox events + consumers |
| Mock payment `callback` endpoint | let any client confirm any payment (P0) | `…/complete` produces a signed callback, dev/test only |
| `schema.sql` run by every service against one database | conflicting schemas, no ownership | Flyway migrations per service |
| Redis wallet balance | money could be lost/duplicated | `campaign_wallets` + `wallet_ledger` |

## 4. Incomplete compared with what a user of the original might expect

* **Google login** cannot be exercised without a Google client id/secret; the code path is reviewed, not tested.
* **Real payment providers**: VNPay/MoMo signatures follow the published contracts and are checked against independent
  implementations (`vnpaySignatureMatchesIndependentImplementation`, `momoSignatureMatchesIndependentImplementation`),
  but no sandbox was called. The original had no real integration either.
* **Refund execution**: the amount and audit row are produced; paying it back is a manual ops action (no provider refund API).
* **Old data**: there is no automated migration of rows from the original shared schema (see ACCEPTANCE_MATRIX `P3-MIG-LEGACY`
  and `docs/runbooks/legacy-data-migration.md`).
