const { JwtVerifier } = require("../../security/jwt-verifier");
const { tokenIssuer } = require("../helpers/fixtures");

function verifierFor(issuer, overrides = {}) {
  return new JwtVerifier({
    jwksUri: "http://auth/.well-known/jwks.json", issuer: "hotel-booking-auth", audience: "hotel-booking-internal",
    requiredScope: "notifications.send", fetchImpl: issuer.fetchImpl, ...overrides
  });
}

describe("JwtVerifier", () => {
  const auth = tokenIssuer();
  const verifier = verifierFor(auth);

  test("accepts a valid service token", async () => {
    const claims = await verifier.verify(auth.serviceToken());
    expect(claims.sub).toBe("booking-service");
  });

  test.each([
    ["wrong audience (user token)", { aud: ["hotel-booking-api"] }, "wrong audience"],
    ["wrong issuer", { iss: "someone-else" }, "wrong issuer"],
    ["expired", { exp: Math.floor(Date.now() / 1000) - 3600 }, "expired"],
    ["missing scope", { scope: "inventory.sync" }, "insufficient scope"]
  ])("rejects %s", async (_name, claims, message) => {
    await expect(verifier.verify(auth.serviceToken(claims))).rejects.toThrow(message);
  });

  test("rejects tokens signed by another key, alg none and garbage", async () => {
    const other = tokenIssuer("test-key");   // same kid, different key
    await expect(verifier.verify(other.serviceToken())).rejects.toThrow("bad signature");
    const [, payload] = auth.serviceToken().split(".");
    const none = Buffer.from(JSON.stringify({ alg: "none", kid: "test-key" })).toString("base64url");
    await expect(verifier.verify(`${none}.${payload}.`)).rejects.toThrow("unsupported algorithm");
    await expect(verifier.verify("abc")).rejects.toThrow("malformed");
  });

  test("unknown kid triggers at most one JWKS refresh per interval", async () => {
    let calls = 0;
    const counting = verifierFor(auth, { fetchImpl: async (...args) => { calls += 1; return auth.fetchImpl(...args); } });
    await counting.verify(auth.serviceToken());
    const stranger = tokenIssuer("other-kid");
    await expect(counting.verify(stranger.serviceToken())).rejects.toThrow("unknown key");
    await expect(counting.verify(stranger.serviceToken())).rejects.toThrow("unknown key");
    expect(calls).toBe(1);
  });
});
