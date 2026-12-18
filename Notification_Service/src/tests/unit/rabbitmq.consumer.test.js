const RabbitMqConsumer = require("../../consumers/rabbitmq.consumer");
const { ProviderError, ValidationError } = require("../../utils/errors");
const { envelope, bookingConfirmation } = require("../helpers/fixtures");

function message(body, headers = {}) {
  return { content: Buffer.from(typeof body === "string" ? body : JSON.stringify(body)), properties: { headers, contentType: "application/json" } };
}

function fakeChannel() {
  return { ack: jest.fn(), nack: jest.fn(), sendToQueue: jest.fn() };
}

function consumer(send) {
  return new RabbitMqConsumer({ notificationService: { send: jest.fn(send) }, enabled: true, maxDeliveries: 3, retryBaseDelayMs: 100 });
}

describe("RabbitMqConsumer.handle", () => {
  test("sent → ack", async () => {
    const c = consumer(async () => ({ status: "SENT" }));
    const ch = fakeChannel();
    await c.handle(ch, message(envelope(bookingConfirmation())));
    expect(ch.ack).toHaveBeenCalledTimes(1);
    expect(c.notificationService.send.mock.calls[0][1]).toMatch(/^corr-/);
  });

  test("malformed or invalid → dead-letter without calling providers", async () => {
    const c = consumer(async () => ({}));
    const ch = fakeChannel();
    await c.handle(ch, message("not json"));
    const bad = bookingConfirmation();
    bad.payload.hotelName = "";
    await c.handle(ch, message(envelope(bad)));
    await c.handle(ch, message({ hello: "world" }));
    expect(ch.nack).toHaveBeenCalledTimes(3);
    expect(ch.nack.mock.calls.every((call) => call[1] === false && call[2] === false)).toBe(true);
    expect(c.notificationService.send).not.toHaveBeenCalled();
  });

  test("validation errors from the service are not retried", async () => {
    const c = consumer(async () => { throw new ValidationError("no channel"); });
    const ch = fakeChannel();
    await c.handle(ch, message(envelope(bookingConfirmation())));
    expect(ch.nack).toHaveBeenCalledTimes(1);
    expect(ch.sendToQueue).not.toHaveBeenCalled();
  });

  test("transient failure → delayed retry with growing TTL, then DLQ after maxDeliveries", async () => {
    const c = consumer(async () => { throw new ProviderError("smtp down"); });
    const ch = fakeChannel();
    await c.handle(ch, message(envelope(bookingConfirmation())));
    expect(ch.sendToQueue).toHaveBeenCalledWith("notification.requests.retry", expect.any(Buffer),
      expect.objectContaining({ expiration: "100", headers: expect.objectContaining({ "x-notification-attempt": 2 }) }));
    expect(ch.ack).toHaveBeenCalledTimes(1);

    await c.handle(ch, message(envelope(bookingConfirmation()), { "x-notification-attempt": 2 }));
    expect(ch.sendToQueue.mock.calls[1][2].expiration).toBe("200");

    await c.handle(ch, message(envelope(bookingConfirmation()), { "x-notification-attempt": 3 }));
    expect(ch.nack).toHaveBeenCalledTimes(1);
    expect(ch.sendToQueue).toHaveBeenCalledTimes(2);
  });
});
