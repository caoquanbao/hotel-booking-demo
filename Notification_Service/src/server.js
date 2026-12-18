const http = require("http");
const createApp = require("./app");
const env = require("./config/env");
const logger = require("./utils/logger");

const GmailProvider = require("./providers/gmail.provider");
const TelegramProvider = require("./providers/telegram.provider");
const EmailService = require("./services/email.service");
const TelegramService = require("./services/telegram.service");
const TemplateService = require("./services/template.service");
const RetryService = require("./services/retry.service");
const IdempotencyService = require("./services/idempotency.service");
const NotificationService = require("./services/notification.service");
const RabbitMqConsumer = require("./consumers/rabbitmq.consumer");
const { JwtVerifier } = require("./security/jwt-verifier");

async function createIdempotencyStore() {
  if (!env.redisUrl) {
    if (env.nodeEnv === "production") {
      throw new Error("REDIS_URL is required in production (idempotency must survive restarts and be shared)");
    }
    logger.warn("REDIS_URL not set: using in-memory idempotency store (single instance, lost on restart)");
    return { store: new IdempotencyService.MemoryIdempotencyStore(), close: async () => {} };
  }
  const { createClient } = require("redis");
  const client = createClient({ url: env.redisUrl, socket: { reconnectStrategy: (retries) => Math.min(retries * 200, 5000) } });
  client.on("error", (err) => logger.warn("Redis error", { reason: err.message }));
  await client.connect();
  return { store: new IdempotencyService.RedisIdempotencyStore(client), close: async () => client.quit().catch(() => {}) };
}

async function startServer() {
  if (env.nodeEnv === "production" && !env.httpAuthEnabled) {
    throw new Error("HTTP_AUTH_ENABLED=false is not allowed in production");
  }
  const { store, close: closeStore } = await createIdempotencyStore();
  const idempotencyService = new IdempotencyService({ store });
  const notificationService = new NotificationService({
    emailService: new EmailService(new GmailProvider()),
    telegramService: new TelegramService(new TelegramProvider()),
    templateService: new TemplateService(),
    retryService: new RetryService(),
    idempotencyService
  });
  const consumer = new RabbitMqConsumer({ notificationService });
  const verifier = env.httpAuthEnabled
    ? new JwtVerifier({ jwksUri: env.jwksUri, issuer: env.jwtIssuer, audience: env.jwtAudience, requiredScope: env.jwtRequiredScope })
    : null;
  if (!verifier) {
    logger.warn("HTTP_AUTH_ENABLED=false: the internal notification API accepts unauthenticated requests");
  }

  const readiness = async () => {
    const checks = { rabbitmq: consumer.isReady() ? "UP" : "DOWN", idempotencyStore: "UP" };
    try {
      await idempotencyService.ping();
    } catch {
      checks.idempotencyStore = "DOWN";
    }
    return { ready: Object.values(checks).every((v) => v === "UP"), checks };
  };

  const server = http.createServer(createApp({ notificationService, verifier, readiness }));
  await consumer.start();
  server.listen(env.port, () => logger.info("Notification service listening", { port: env.port, mailEnabled: env.mailEnabled, telegramEnabled: env.telegramEnabled }));

  const shutdown = async (signal) => {
    logger.info("Shutting down", { signal });
    server.close();
    await consumer.stop();
    await closeStore();
    process.exit(0);
  };
  process.on("SIGTERM", () => shutdown("SIGTERM"));
  process.on("SIGINT", () => shutdown("SIGINT"));
}

if (require.main === module) {
  startServer().catch((error) => {
    logger.error("Failed to start notification service", { errorMessage: error.message });
    process.exit(1);
  });
}

module.exports = { startServer };
