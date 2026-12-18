/**
 * Real RabbitMQ + Redis (Testcontainers). Needs Docker; set SKIP_CONTAINER_TESTS=true to skip.
 */
const amqplib = require("amqplib");
const { createClient } = require("redis");
const { GenericContainer, Wait } = require("testcontainers");
const RabbitMqConsumer = require("../../consumers/rabbitmq.consumer");
const NotificationService = require("../../services/notification.service");
const RetryService = require("../../services/retry.service");
const IdempotencyService = require("../../services/idempotency.service");
const TemplateService = require("../../services/template.service");
const { ProviderError } = require("../../utils/errors");
const { envelope, bookingConfirmation } = require("../helpers/fixtures");

const run = process.env.SKIP_CONTAINER_TESTS === "true" ? describe.skip : describe;
jest.setTimeout(180_000);

async function until(predicate, timeoutMs = 20_000) {
  const start = Date.now();
  while (Date.now() - start < timeoutMs) {
    if (await predicate()) {
      return;
    }
    await new Promise((r) => setTimeout(r, 100));
  }
  throw new Error("condition not met in time");
}

run("RabbitMQ consumer with Redis idempotency", () => {
  let rabbit;
  let redis;
  let url;
  let redisClient;
  let publisher;
  let pubChannel;
  const consumers = [];

  beforeAll(async () => {
    [rabbit, redis] = await Promise.all([
      new GenericContainer("rabbitmq:3.13-management-alpine").withExposedPorts(5672)
        .withWaitStrategy(Wait.forLogMessage(/Server startup complete/)).start(),
      new GenericContainer("redis:7-alpine").withExposedPorts(6379).start()
    ]);
    url = `amqp://guest:guest@${rabbit.getHost()}:${rabbit.getMappedPort(5672)}`;
    redisClient = createClient({ url: `redis://${redis.getHost()}:${redis.getMappedPort(6379)}` });
    await redisClient.connect();
    publisher = await amqplib.connect(url);
    pubChannel = await publisher.createConfirmChannel();
  });

  afterAll(async () => {
    await Promise.allSettled(consumers.map((c) => c.stop()));
    await publisher?.close().catch(() => {});
    await redisClient?.quit().catch(() => {});
    await Promise.allSettled([rabbit?.stop(), redis?.stop()]);
  });

  async function startConsumer(queue, emailSend, options = {}) {
    const emailService = { send: jest.fn(emailSend) };
    const notificationService = new NotificationService({
      emailService,
      telegramService: { send: jest.fn() },
      templateService: new TemplateService(),
      retryService: new RetryService({ maxAttempts: 1, baseDelayMs: 1 }),
      idempotencyService: new IdempotencyService({ store: new IdempotencyService.RedisIdempotencyStore(redisClient, `test:${queue}:`) })
    });
    const consumer = new RabbitMqConsumer({
      notificationService, enabled: true, url, queue, routingKeys: [`test.${queue}`],
      maxDeliveries: 3, retryBaseDelayMs: 200, reconnectDelayMs: 500, ...options
    });
    await consumer.start();
    consumers.push(consumer);
    return { consumer, emailService };
  }

  async function publish(queue, body) {
    pubChannel.publish("hotel.events", `test.${queue}`, Buffer.from(typeof body === "string" ? body : JSON.stringify(body)),
      { persistent: true, contentType: "application/json" });
    await pubChannel.waitForConfirms();
  }

  test("redelivered events with the same idempotency key are sent once, even across two instances", async () => {
    const queue = "q-dup";
    const a = await startConsumer(queue, async () => ({ provider: "gmail", dryRun: true }));
    const b = await startConsumer(queue, async () => ({ provider: "gmail", dryRun: true }));
    const notification = bookingConfirmation();
    for (let i = 0; i < 10; i += 1) {
      await publish(queue, envelope(notification));   // new eventId each time, same idempotency key (outbox redelivery)
    }
    await until(async () => (await redisClient.get(`test:${queue}:${notification.metadata.idempotencyKey}`))?.includes("COMPLETED"));
    await until(async () => (await pubChannel.checkQueue(queue)).messageCount === 0);
    await new Promise((r) => setTimeout(r, 500));
    expect(a.emailService.send.mock.calls.length + b.emailService.send.mock.calls.length).toBe(1);
  });

  test("poison messages go straight to the DLQ", async () => {
    const queue = "q-poison";
    const { emailService } = await startConsumer(queue, async () => ({}));
    await publish(queue, "not json at all");
    const invalid = bookingConfirmation();
    invalid.type = "UNKNOWN";
    await publish(queue, envelope(invalid));
    await until(async () => (await pubChannel.checkQueue(`${queue}.dlq`)).messageCount === 2);
    expect(emailService.send).not.toHaveBeenCalled();
  });

  test("transient provider failures are retried through the retry queue until they succeed", async () => {
    const queue = "q-retry";
    let calls = 0;
    const { emailService } = await startConsumer(queue, async () => {
      calls += 1;
      if (calls < 3) {
        throw new ProviderError("smtp temporarily down");
      }
      return { provider: "gmail" };
    });
    await publish(queue, envelope(bookingConfirmation()));
    await until(() => calls === 3);
    await until(async () => (await pubChannel.checkQueue(`${queue}.retry`)).messageCount === 0);
    expect(emailService.send).toHaveBeenCalledTimes(3);
    expect((await pubChannel.checkQueue(`${queue}.dlq`)).messageCount).toBe(0);
  });

  test("a permanently failing message ends in the DLQ after maxDeliveries", async () => {
    const queue = "q-dead";
    const { emailService } = await startConsumer(queue, async () => { throw new ProviderError("mailbox rejected"); });
    await publish(queue, envelope(bookingConfirmation()));
    await until(async () => (await pubChannel.checkQueue(`${queue}.dlq`)).messageCount === 1);
    expect(emailService.send).toHaveBeenCalledTimes(3);
  });
});
