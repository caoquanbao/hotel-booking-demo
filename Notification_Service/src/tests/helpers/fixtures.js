const crypto = require("crypto");

function envelope(notification, overrides = {}) {
  return {
    eventId: crypto.randomUUID(),
    eventType: "notification.requested",
    eventVersion: 1,
    occurredAt: new Date().toISOString(),
    producer: "booking-service",
    correlationId: "corr-" + crypto.randomUUID().slice(0, 8),
    traceId: null,
    aggregateType: "Booking",
    aggregateId: "42",
    payload: notification,
    ...overrides
  };
}

function bookingConfirmation(key = "booking-confirmation-" + crypto.randomUUID()) {
  return {
    type: "BOOKING_CONFIRMATION",
    recipient: { email: "guest@example.com", name: "guest@example.com" },
    payload: { bookingCode: "42", hotelName: "Sea <View>", checkInDate: "2027-01-01", checkOutDate: "2027-01-02", totalAmount: "1000000.00" },
    metadata: { idempotencyKey: key }
  };
}

function loginOtp(key = "login-otp-" + crypto.randomUUID()) {
  return {
    type: "LOGIN_OTP",
    recipient: { email: "user@example.com", name: "user@example.com" },
    payload: { otp: "482913", expiredInMinutes: 5 },
    metadata: { idempotencyKey: key }
  };
}

/** RSA key pair + JWKS + token signer mimicking Auth's service tokens. */
function tokenIssuer(kid = "test-key") {
  const { publicKey, privateKey } = crypto.generateKeyPairSync("rsa", { modulusLength: 2048 });
  const jwk = { ...publicKey.export({ format: "jwk" }), kid, use: "sig", alg: "RS256" };
  const sign = (claims, header = {}) => {
    const h = Buffer.from(JSON.stringify({ alg: "RS256", typ: "JWT", kid, ...header })).toString("base64url");
    const p = Buffer.from(JSON.stringify(claims)).toString("base64url");
    const s = crypto.sign("RSA-SHA256", Buffer.from(`${h}.${p}`), privateKey).toString("base64url");
    return `${h}.${p}.${s}`;
  };
  const now = () => Math.floor(Date.now() / 1000);
  const serviceToken = (overrides = {}) => sign({
    iss: "hotel-booking-auth", aud: ["hotel-booking-internal"], sub: "booking-service", scope: "notifications.send",
    typ: "service", iat: now(), exp: now() + 300, jti: crypto.randomUUID(), ...overrides
  });
  const fetchImpl = async () => ({ ok: true, json: async () => ({ keys: [jwk] }) });
  return { jwk, sign, serviceToken, fetchImpl };
}

module.exports = { envelope, bookingConfirmation, loginOtp, tokenIssuer };
