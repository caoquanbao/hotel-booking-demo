const metrics = require("../utils/metrics");
const amqplib = require("amqplib");
const env = require("../config/env");
const logger = require("../utils/logger");
const { notificationSchema, describeIssues } = require("../validators/notification.validator");
const { ValidationError } = require("../utils/errors");

const ATTEMPT_HEADER = "x-notification-attempt";

/**
 * Consumes `notification.requested` events (the services' outboxes publish them to the `hotel.events` topic exchange).
 *
 * Delivery is at-least-once; the idempotency key in each request makes sending at-most-once per key. Outcomes:
 *   - sent or duplicate            → ack
 *   - malformed / invalid request  → reject without requeue → `<queue>.dlq` (poison message, never retried)
 *   - transient failure            → re-published to `<queue>.retry` with a growing TTL; after `maxDeliveries`
 *                                    attempts → `<queue>.dlq`
 */
class RabbitMqConsumer {
  constructor({ notificationService, enabled = env.rabbitmqEnabled, url = env.rabbitmqUrl, exchange = env.rabbitmqExchange,
    deadLetterExchange = env.rabbitmqDeadLetterExchange, queue = env.rabbitmqNotificationQueue, routingKeys = env.rabbitmqRoutingKeys,
    prefetch = env.rabbitmqPrefetch, maxDeliveries = env.rabbitmqMaxDeliveries, retryBaseDelayMs = env.rabbitmqRetryBaseDelayMs,
    reconnectDelayMs = 5000, amqp = amqplib }) {
    Object.assign(this, { notificationService, enabled, url, exchange, deadLetterExchange, queue, routingKeys, prefetch,
      maxDeliveries, retryBaseDelayMs, reconnectDelayMs, amqp });
    this.connection = null;
    this.channel = null;
    this.stopped = false;
    this.inFlight = new Set();
  }

  get retryQueue() {
    return `${this.queue}.retry`;
  }

  get deadLetterQueue() {
    return `${this.queue}.dlq`;
  }

  isReady() {
    return !this.enabled || Boolean(this.channel);
  }

  async start() {
    if (!this.enabled) {
      logger.info("RabbitMQ consumer disabled");
      return;
    }
    this.stopped = false;
    await this.connect();
  }

  async connect() {
    try {
      const connection = await this.amqp.connect(this.url);
      connection.on("error", (err) => logger.warn("RabbitMQ connection error", { reason: err.message }));
      connection.on("close", () => {
        this.channel = null;
        this.connection = null;
        if (!this.stopped) {
          logger.warn("RabbitMQ connection closed, reconnecting");
          this.scheduleReconnect();
        }
      });
      const channel = await connection.createChannel();
      await this.declareTopology(channel);
      await channel.prefetch(this.prefetch);
      await channel.consume(this.queue, (msg) => {
        if (msg) {
          const task = this.handle(channel, msg).finally(() => this.inFlight.delete(task));
          this.inFlight.add(task);
        }
      });
      this.connection = connection;
      this.channel = channel;
      logger.info("RabbitMQ consumer started", { queue: this.queue, routingKeys: this.routingKeys });
    } catch (err) {
      logger.warn("RabbitMQ unavailable, retrying", { reason: err.message });
      this.scheduleReconnect();
    }
  }

  scheduleReconnect() {
    if (this.stopped || this.reconnectTimer) {
      return;
    }
    this.reconnectTimer = setTimeout(() => {
      this.reconnectTimer = null;
      this.connect();
    }, this.reconnectDelayMs);
  }

  async declareTopology(channel) {
    await channel.assertExchange(this.exchange, "topic", { durable: true });
    await channel.assertExchange(this.deadLetterExchange, "direct", { durable: true });
    // same arguments as platform-common EventTopology.consumerQueue (queue arguments must match exactly)
    await channel.assertQueue(this.queue, {
      durable: true,
      deadLetterExchange: this.deadLetterExchange,
      deadLetterRoutingKey: this.deadLetterQueue
    });
    await channel.assertQueue(this.deadLetterQueue, { durable: true });
    await channel.bindQueue(this.deadLetterQueue, this.deadLetterExchange, this.deadLetterQueue);
    // delayed retry: messages wait here (per-message TTL), then dead-letter back to the main queue
    await channel.assertQueue(this.retryQueue, {
      durable: true,
      deadLetterExchange: "",
      deadLetterRoutingKey: this.queue
    });
    for (const key of this.routingKeys) {
      await channel.bindQueue(this.queue, this.exchange, key);
    }
  }

  /** Decides the outcome of one message; exported for unit tests. */
  async process(msg) {
    let envelope;
    try {
      envelope = JSON.parse(msg.content.toString("utf8"));
    } catch {
      return { outcome: "dead", reason: "malformed JSON" };
    }
    if (!envelope || !envelope.eventId || !envelope.payload) {
      return { outcome: "dead", reason: "not an event envelope" };
    }
    const parsed = notificationSchema.safeParse(envelope.payload);
    if (!parsed.success) {
      return { outcome: "dead", reason: "invalid notification", issues: describeIssues(parsed.error), eventId: envelope.eventId };
    }
    const requestId = envelope.correlationId || envelope.eventId;
    try {
      const result = await this.notificationService.send(parsed.data, requestId);
      return { outcome: "ack", duplicated: Boolean(result.duplicated), eventId: envelope.eventId };
    } catch (err) {
      if (err instanceof ValidationError) {
        return { outcome: "dead", reason: err.message, eventId: envelope.eventId };
      }
      return { outcome: "retry", reason: err.message, eventId: envelope.eventId };
    }
  }

  async handle(channel, msg) {
    const attempt = Number((msg.properties.headers || {})[ATTEMPT_HEADER] || 1);
    const stopTimer = metrics.processing.startTimer();
    const decision = await this.process(msg);
    const outcome = decision.outcome === "ack" ? (decision.duplicated ? "duplicate" : "delivered")
      : decision.outcome === "retry" && attempt < this.maxDeliveries ? "retry_scheduled" : "dead_lettered";
    stopTimer({ outcome });
    metrics.messages.inc({ outcome });
    try {
      if (decision.outcome === "ack") {
        channel.ack(msg);
        return decision;
      }
      if (decision.outcome === "retry" && attempt < this.maxDeliveries) {
        const delay = this.retryBaseDelayMs * 2 ** (attempt - 1);
        channel.sendToQueue(this.retryQueue, msg.content, {
          persistent: true,
          contentType: msg.properties.contentType,
          messageId: msg.properties.messageId,
          type: msg.properties.type,
          expiration: String(delay),
          headers: { ...(msg.properties.headers || {}), [ATTEMPT_HEADER]: attempt + 1 }
        });
        channel.ack(msg);
        logger.warn("Notification delivery failed, retry scheduled", { eventId: decision.eventId, attempt, delayMs: delay, reason: decision.reason });
        return decision;
      }
      channel.nack(msg, false, false);
      logger.error("Notification dead-lettered", {
        eventId: decision.eventId, attempt, reason: decision.reason, issues: decision.issues
      });
      return decision;
    } catch (err) {
      logger.error("Failed to settle RabbitMQ message", { reason: err.message });
      return decision;
    }
  }

  async stop() {
    this.stopped = true;
    clearTimeout(this.reconnectTimer);
    await Promise.allSettled([...this.inFlight]);
    if (this.connection) {
      await this.connection.close().catch(() => {});
    }
    this.channel = null;
    this.connection = null;
  }
}

module.exports = RabbitMqConsumer;
