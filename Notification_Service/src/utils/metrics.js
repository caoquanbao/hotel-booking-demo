const client = require("prom-client");

/**
 * Prometheus metrics for the Notification service (scraped from GET /metrics inside the private network, like the
 * Java services' /actuator/prometheus). One registry per process.
 */
const registry = new client.Registry();
registry.setDefaultLabels({ application: "notification-service" });
client.collectDefaultMetrics({ register: registry });

const messages = new client.Counter({
  name: "notification_messages_total",
  help: "RabbitMQ notification requests by outcome",
  labelNames: ["outcome"], // delivered | duplicate | retry_scheduled | dead_lettered
  registers: [registry]
});

const processing = new client.Histogram({
  name: "notification_message_processing_seconds",
  help: "Time to validate, render and send one notification request",
  labelNames: ["outcome"],
  buckets: [0.01, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10],
  registers: [registry]
});

module.exports = { registry, messages, processing };
