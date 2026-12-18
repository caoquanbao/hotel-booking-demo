// Quiet logs during tests unless LOG_LEVEL is set explicitly; providers stay in dry-run.
process.env.LOG_LEVEL = process.env.LOG_LEVEL || "error";
process.env.MAIL_ENABLED = "false";
process.env.TELEGRAM_ENABLED = "false";
// The consumer is on by default in the service; tests that need it start their own against Testcontainers.
process.env.RABBITMQ_ENABLED = process.env.RABBITMQ_ENABLED || "false";
