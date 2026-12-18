const fs = require("fs");
const path = require("path");
const dotenv = require("dotenv");

const candidateEnvPaths = [
  process.env.NOTIFICATION_ENV_FILE,
  path.resolve(__dirname, "../../.env"),
  path.resolve(__dirname, "../../.env.local"),
  path.resolve(__dirname, "../../../.env"),
  path.resolve(__dirname, "../../../.env.local")
].filter(Boolean);

let loadedEnvPath = null;

for (const candidatePath of candidateEnvPaths) {
  if (fs.existsSync(candidatePath)) {
    dotenv.config({ path: candidatePath });
    loadedEnvPath = candidatePath;
    break;
  }
}

function parseBoolean(value, defaultValue = false) {
  if (value === undefined) {
    return defaultValue;
  }

  return String(value).trim().toLowerCase() === "true";
}

function parseNumber(value, defaultValue) {
  const parsed = Number(value);
  return Number.isFinite(parsed) ? parsed : defaultValue;
}

function parseList(value, defaultValue) {
  if (!value) {
    return defaultValue;
  }
  return String(value).split(",").map((v) => v.trim()).filter(Boolean);
}

module.exports = Object.freeze({
  envFilePath: loadedEnvPath,
  nodeEnv: process.env.NODE_ENV || "development",
  port: parseNumber(process.env.PORT, 3004),
  serviceName: process.env.SERVICE_NAME || "notification-service",
  logLevel: process.env.LOG_LEVEL || "info",
  // Providers default to dry-run: nothing is sent unless explicitly enabled.
  mailEnabled: parseBoolean(process.env.MAIL_ENABLED, false),
  mailFrom: process.env.MAIL_FROM || "Hotel Booking Demo <no-reply@example.com>",
  mailHost: process.env.MAIL_HOST || "smtp.gmail.com",
  mailPort: parseNumber(process.env.MAIL_PORT, 587),
  mailSecure: parseBoolean(process.env.MAIL_SECURE, false),
  mailUser: process.env.MAIL_USER || "",
  mailPass: process.env.MAIL_PASS || "",
  telegramEnabled: parseBoolean(process.env.TELEGRAM_ENABLED, false),
  telegramBotToken: process.env.TELEGRAM_BOT_TOKEN || "",
  telegramDefaultChatId: process.env.TELEGRAM_DEFAULT_CHAT_ID || "",
  telegramApiBaseUrl: process.env.TELEGRAM_API_BASE_URL || "https://api.telegram.org",
  providerTimeoutMs: parseNumber(process.env.PROVIDER_TIMEOUT_MS, 5000),
  // RabbitMQ: notification.requested events from the services' outboxes
  rabbitmqEnabled: parseBoolean(process.env.RABBITMQ_ENABLED, false),
  rabbitmqUrl: process.env.RABBITMQ_URL || "amqp://guest:guest@localhost:5672",
  rabbitmqExchange: process.env.RABBITMQ_EXCHANGE || "hotel.events",
  rabbitmqDeadLetterExchange: process.env.RABBITMQ_DLX || "hotel.events.dlx",
  rabbitmqNotificationQueue: process.env.RABBITMQ_NOTIFICATION_QUEUE || "notification.requests",
  rabbitmqRoutingKeys: parseList(process.env.RABBITMQ_ROUTING_KEYS, ["notification.requested"]),
  rabbitmqPrefetch: parseNumber(process.env.RABBITMQ_PREFETCH, 10),
  rabbitmqMaxDeliveries: parseNumber(process.env.RABBITMQ_MAX_DELIVERIES, 5),
  rabbitmqRetryBaseDelayMs: parseNumber(process.env.RABBITMQ_RETRY_BASE_DELAY_MS, 5000),
  // Idempotency store: Redis when REDIS_URL is set (shared across instances and restarts), memory otherwise
  redisUrl: process.env.REDIS_URL || "",
  retryMaxAttempts: parseNumber(process.env.RETRY_MAX_ATTEMPTS, 3),
  retryBaseDelayMs: parseNumber(process.env.RETRY_BASE_DELAY_MS, 500),
  idempotencyTtlMs: parseNumber(process.env.IDEMPOTENCY_TTL_MS, 7 * 24 * 60 * 60 * 1000),
  idempotencyProcessingTtlMs: parseNumber(process.env.IDEMPOTENCY_PROCESSING_TTL_MS, 2 * 60 * 1000),
  // Internal HTTP API: service tokens issued by Auth (RS256, JWKS)
  httpAuthEnabled: parseBoolean(process.env.HTTP_AUTH_ENABLED, true),
  jwksUri: process.env.AUTH_JWKS_URI || "http://localhost:8080/.well-known/jwks.json",
  jwtIssuer: process.env.JWT_ISSUER || "hotel-booking-auth",
  jwtAudience: process.env.JWT_INTERNAL_AUDIENCE || "hotel-booking-internal",
  jwtRequiredScope: process.env.JWT_REQUIRED_SCOPE || "notifications.send"
});
