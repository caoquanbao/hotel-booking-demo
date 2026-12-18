const crypto = require("crypto");

class TokenError extends Error {}

function b64urlJson(part) {
  return JSON.parse(Buffer.from(part, "base64url").toString("utf8"));
}

/**
 * Minimal RS256 verifier for Auth's service tokens: signature against the JWKS (cached, refreshed at most once a
 * minute on an unknown kid), then iss, aud, exp/nbf (60 s skew) and the required scope. No external JWT library.
 */
class JwtVerifier {
  constructor({ jwksUri, issuer, audience, requiredScope, fetchImpl, clockSkewSec = 60, minRefreshMs = 60_000 }) {
    this.jwksUri = jwksUri;
    this.issuer = issuer;
    this.audience = audience;
    this.requiredScope = requiredScope;
    this.fetch = fetchImpl || globalThis.fetch;
    this.clockSkewSec = clockSkewSec;
    this.minRefreshMs = minRefreshMs;
    this.keys = new Map();
    this.lastFetch = 0;
  }

  async verify(token) {
    const parts = typeof token === "string" ? token.split(".") : [];
    if (parts.length !== 3) {
      throw new TokenError("malformed token");
    }
    let header;
    let claims;
    try {
      header = b64urlJson(parts[0]);
      claims = b64urlJson(parts[1]);
    } catch {
      throw new TokenError("malformed token");
    }
    if (header.alg !== "RS256") {
      throw new TokenError("unsupported algorithm");
    }
    const key = await this.key(header.kid);
    const ok = crypto.verify("RSA-SHA256", Buffer.from(`${parts[0]}.${parts[1]}`), key, Buffer.from(parts[2], "base64url"));
    if (!ok) {
      throw new TokenError("bad signature");
    }
    const now = Math.floor(Date.now() / 1000);
    if (claims.iss !== this.issuer) {
      throw new TokenError("wrong issuer");
    }
    const audiences = Array.isArray(claims.aud) ? claims.aud : [claims.aud];
    if (!audiences.includes(this.audience)) {
      throw new TokenError("wrong audience");
    }
    if (typeof claims.exp !== "number" || claims.exp + this.clockSkewSec < now) {
      throw new TokenError("expired");
    }
    if (typeof claims.nbf === "number" && claims.nbf - this.clockSkewSec > now) {
      throw new TokenError("not yet valid");
    }
    const scopes = typeof claims.scope === "string" ? claims.scope.split(" ") : Array.isArray(claims.scope) ? claims.scope : [];
    if (this.requiredScope && !scopes.includes(this.requiredScope)) {
      throw new TokenError("insufficient scope");
    }
    return claims;
  }

  async key(kid) {
    if (this.keys.has(kid)) {
      return this.keys.get(kid);
    }
    if (Date.now() - this.lastFetch >= this.minRefreshMs || this.keys.size === 0) {
      await this.refresh();
    }
    const key = this.keys.get(kid);
    if (!key) {
      throw new TokenError("unknown key");
    }
    return key;
  }

  async refresh() {
    this.lastFetch = Date.now();
    const response = await this.fetch(this.jwksUri, { signal: AbortSignal.timeout(3000) });
    if (!response.ok) {
      throw new TokenError("jwks unavailable");
    }
    const { keys = [] } = await response.json();
    const next = new Map();
    for (const jwk of keys) {
      if (jwk.kty === "RSA" && (!jwk.use || jwk.use === "sig")) {
        next.set(jwk.kid, crypto.createPublicKey({ key: jwk, format: "jwk" }));
      }
    }
    this.keys = next;
  }
}

module.exports = { JwtVerifier, TokenError };
