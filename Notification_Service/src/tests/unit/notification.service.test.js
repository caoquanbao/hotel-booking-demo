const NotificationService = require("../../services/notification.service");
const RetryService = require("../../services/retry.service");
const IdempotencyService = require("../../services/idempotency.service");
const TemplateService = require("../../services/template.service");
const { ProviderError } = require("../../utils/errors");
const { bookingConfirmation } = require("../helpers/fixtures");

function build(emailSend) {
  const emailService = { send: jest.fn(emailSend) };
  const telegramService = { send: jest.fn().mockResolvedValue({ provider: "telegram", dryRun: true }) };
  const service = new NotificationService({
    emailService,
    telegramService,
    templateService: new TemplateService(),
    retryService: new RetryService({ maxAttempts: 2, baseDelayMs: 1 }),
    idempotencyService: new IdempotencyService({ ttlMs: 10_000, processingTtlMs: 10_000 })
  });
  return { service, emailService, telegramService };
}

describe("NotificationService", () => {
  test("sends once per idempotency key and returns the cached result to duplicates", async () => {
    const { service, emailService } = build(async () => ({ provider: "gmail", dryRun: true }));
    const n = bookingConfirmation();
    const first = await service.send(n, "r1");
    const second = await service.send(n, "r2");
    expect(first.status).toBe("SENT");
    expect(first.recipient).toBe("g***@example.com");
    expect(second.duplicated).toBe(true);
    expect(emailService.send).toHaveBeenCalledTimes(1);
  });

  test("a failed send releases the key so a later retry can succeed", async () => {
    let fail = true;
    const { service, emailService } = build(async () => {
      if (fail) {
        throw new ProviderError("smtp down");
      }
      return { provider: "gmail" };
    });
    const n = bookingConfirmation();
    await expect(service.send(n, "r1")).rejects.toThrow("smtp down");
    expect(emailService.send).toHaveBeenCalledTimes(2);   // in-process retry
    fail = false;
    expect((await service.send(n, "r2")).status).toBe("SENT");
  });

  test("ops alerts go to telegram", async () => {
    const { service, telegramService } = build(async () => ({}));
    await service.send({
      type: "PAYMENT_FAILED", recipient: {},
      payload: { bookingCode: "1", paymentCode: "P", amount: "1", reason: "x" }, metadata: { idempotencyKey: "pf-1" }
    }, "r");
    expect(telegramService.send).toHaveBeenCalledTimes(1);
  });
});
