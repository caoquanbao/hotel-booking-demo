const IdempotencyService = require("../../services/idempotency.service");

describe("IdempotencyService (memory store)", () => {
  test("second begin with the same key is a duplicate", async () => {
    const service = new IdempotencyService({ ttlMs: 1000, processingTtlMs: 1000 });
    expect((await service.begin("k")).duplicated).toBe(false);
    const second = await service.begin("k");
    expect(second.duplicated).toBe(true);
    expect(second.record.status).toBe("PROCESSING");
  });

  test("completed results are returned to duplicates", async () => {
    const service = new IdempotencyService({ ttlMs: 1000, processingTtlMs: 1000 });
    await service.begin("k");
    await service.complete("k", { status: "SENT" });
    const dup = await service.begin("k");
    expect(dup.record.status).toBe("COMPLETED");
    expect(dup.record.result).toEqual({ status: "SENT" });
  });

  test("failure releases the key and a stuck PROCESSING key expires", async () => {
    const service = new IdempotencyService({ ttlMs: 1000, processingTtlMs: 30 });
    await service.begin("a");
    await service.fail("a");
    expect((await service.begin("a")).duplicated).toBe(false);

    await service.begin("b");
    await new Promise((r) => setTimeout(r, 50));
    expect((await service.begin("b")).duplicated).toBe(false);
  });

  test("requests without a key are never de-duplicated", async () => {
    const service = new IdempotencyService();
    expect((await service.begin(undefined)).skipped).toBe(true);
  });
});
