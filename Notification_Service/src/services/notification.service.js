const { CHANNELS, resolveChannelByType } = require("../constants/channels");
const logger = require("../utils/logger");
const { maskEmail } = require("../utils/html");
const { ConflictError, ValidationError } = require("../utils/errors");

/**
 * Renders and sends one notification. Used by the RabbitMQ consumer (main path) and the internal HTTP API.
 * Never logs payloads: they can contain one-time codes and links.
 */
class NotificationService {
  constructor({ emailService, telegramService, templateService, retryService, idempotencyService }) {
    this.emailService = emailService;
    this.telegramService = telegramService;
    this.templateService = templateService;
    this.retryService = retryService;
    this.idempotencyService = idempotencyService;
  }

  async send(notification, requestId) {
    const channel = resolveChannelByType(notification.type);

    if (!channel) {
      throw new ValidationError(`No channel mapping found for notification type ${notification.type}`);
    }

    const idempotencyKey = notification.metadata && notification.metadata.idempotencyKey;
    const check = await this.idempotencyService.begin(idempotencyKey);

    if (check.duplicated) {
      logger.info("Duplicate notification request detected", { requestId, type: notification.type, idempotencyKey });

      if (check.record.status === "PROCESSING") {
        throw new ConflictError("Notification with this idempotency key is already being processed", { idempotencyKey });
      }

      return {
        channel,
        duplicated: true,
        type: notification.type,
        idempotencyKey,
        cachedResult: check.record.result
      };
    }

    let template;
    try {
      template = this.templateService.render(notification);
    } catch (error) {
      await this.idempotencyService.fail(idempotencyKey);
      throw error;
    }

    try {
      const providerResult = await this.retryService.execute(
        async () => {
          if (channel === CHANNELS.EMAIL) {
            return this.emailService.send({ recipient: notification.recipient, template, requestId });
          }
          return this.telegramService.send({ recipient: notification.recipient, template, requestId });
        },
        { requestId, type: notification.type }
      );

      const result = {
        status: "SENT",
        type: notification.type,
        channel,
        recipient: channel === CHANNELS.EMAIL ? maskEmail(notification.recipient.email) : "ops",
        idempotencyKey: idempotencyKey || null,
        dryRun: Boolean(providerResult && providerResult.dryRun),
        sentAt: new Date().toISOString()
      };

      await this.idempotencyService.complete(idempotencyKey, result);
      logger.info("Notification sent", { requestId, type: notification.type, channel, dryRun: result.dryRun });
      return result;
    } catch (error) {
      await this.idempotencyService.fail(idempotencyKey);
      throw error;
    }
  }
}

module.exports = NotificationService;
