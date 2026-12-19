const request = require("supertest");
const createApp = require("../../app");
const NotificationService = require("../../services/notification.service");
const RetryService = require("../../services/retry.service");
const IdempotencyService = require("../../services/idempotency.service");
const TemplateService = require("../../services/template.service");
const { JwtVerifier } = require("../../security/jwt-verifier");
const { tokenIssuer, loginOtp } = require("../helpers/fixtures");

describe("internal HTTP API", () => {
  const auth = tokenIssuer();
  const emailService = { send: jest.fn().mockResolvedValue({ provider: "gmail", dryRun: true }) };
  const app = createApp({
    notificationService: new NotificationService({
      emailService,
      telegramService: { send: jest.fn() },
      templateService: new TemplateService(),
      retryService: new RetryService({ maxAttempts: 1, baseDelayMs: 1 }),
      idempotencyService: new IdempotencyService()
    }),
    verifier: new JwtVerifier({
      jwksUri: "http://auth/jwks", issuer: "hotel-booking-auth", audience: "hotel-booking-internal",
      requiredScope: "notifications.send", fetchImpl: auth.fetchImpl
    }),
    readiness: async () => ({ ready: false, checks: { rabbitmq: "DOWN" } })
  });

  test("requires a service token with the notifications.send scope", async () => {
    await request(app).post("/api/notifications/send").send(loginOtp()).expect(401);
    await request(app).post("/api/notifications/send").set("Authorization", "Bearer garbage").send(loginOtp()).expect(401);
    const userToken = auth.serviceToken({ aud: ["hotel-booking-api"] });
    await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${userToken}`).send(loginOtp()).expect(401);
    const noScope = auth.serviceToken({ scope: "inventory.sync" });
    await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${noScope}`).send(loginOtp()).expect(403);
    expect(emailService.send).not.toHaveBeenCalled();
  });

  test("sends with a valid token, de-duplicates, and never echoes payload values in errors", async () => {
    const token = auth.serviceToken();
    const body = loginOtp();
    const ok = await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${token}`).send(body).expect(200);
    expect(ok.body.data.status).toBe("SENT");
    expect(JSON.stringify(ok.body)).not.toContain("482913");
    const dup = await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${token}`).send(body).expect(200);
    expect(dup.body.data.duplicated).toBe(true);
    expect(emailService.send).toHaveBeenCalledTimes(1);

    const bad = loginOtp();
    bad.payload.otp = "12ab-secret";
    const res = await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${token}`).send(bad).expect(400);
    expect(JSON.stringify(res.body)).not.toContain("12ab-secret");
    await request(app).post("/api/notifications/send").set("Authorization", `Bearer ${token}`)
      .set("Content-Type", "application/json").send("{not json").expect(400);
  });

  test("health endpoints", async () => {
    await request(app).get("/health/live").expect(200);
    const ready = await request(app).get("/health/ready").expect(503);
    expect(ready.body.checks.rabbitmq).toBe("DOWN");
    await request(app).get("/nope").expect(404);
    const metricsRes = await request(app).get("/metrics").expect(200);
    expect(metricsRes.text).toContain("notification_messages_total");
    expect(metricsRes.text).toContain('application="notification-service"');
  });
});
