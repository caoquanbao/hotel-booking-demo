# ADR-0010 — RS256 JWT with JWKS, refresh rotation, client-credentials service tokens

**Status:** Accepted (M2, used by every service since M3–M6)

## Context
All services shared one HS256 secret, so any service could mint a token for any user. Tokens had no issuer or
audience. `tokenVersion` existed but was never checked, and Renter and Notification had no authentication at all
(AUDIT SEC-04/05/13).

## Decision
* **Only Auth can sign.** Auth signs RS256 access tokens with a key id (`kid`) and publishes the public keys at
  `/.well-known/jwks.json`. The gateway, Booking, Renter and Notification validate the signature against the JWKS, plus
  the issuer `hotel-booking-auth`, the audience and the expiry. They refresh the key set when an unknown `kid` appears.
* **Two audiences.** `hotel-booking-api` is for user tokens: subject is the user id, plus `email`, `roles`, token
  version `tv` and a type claim. `hotel-booking-internal` is for service tokens issued by
  `POST /api/auth/oauth2/token` (client credentials, clients and secrets from the environment) with explicit scopes:
  the services get `notifications.send`; Booking's partner inventory API also accepts `inventory.sync` for partner
  clients, none of which is configured by default. A user token is not accepted where a scope is required, and a service token
  carries no user roles.
* **Revocation without a blacklist.** Access tokens live 15 minutes. Inside Auth, `tv` is checked against the user's
  current token version, which changes on a password change or "log out everywhere". Other services accept a token
  until it expires, a bounded window that is accepted as a trade-off.
* **Refresh tokens** are opaque random values, stored only as a SHA-256 hash and valid for 7 days. Every refresh locks
  the row, revokes it and issues a successor in the same family. Presenting an already-rotated token revokes the whole
  family (theft detection).
* **Keys.** The `dev`/`test` profiles generate an ephemeral key pair at startup. Other profiles require
  `JWT_PRIVATE_KEY_PEM`/`JWT_PUBLIC_KEY_PEM` and do not start without them.

## Alternatives considered
* *Shared HS256 secret* — every verifier is also a signer. Rejected.
* *Opaque tokens with introspection* — every request would call Auth, making Auth a runtime dependency of every call.
  Rejected; JWKS validation is local.
* *mTLS between services* — stronger transport identity, but needs a PKI that compose does not provide. Service
  tokens give per-scope authorization now; mTLS can be added under them later.

## Consequences
* Key rotation means publishing the new key in the JWKS before signing with it, and keeping the old key until the
  longest token TTL has passed. There is no procedure for this yet (see docs/runbooks/deployment.md).
* With the dev profile, tokens are invalidated on every Auth restart.
