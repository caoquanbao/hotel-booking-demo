const telegramConfig = require("../config/telegram.config");
const env = require("../config/env");
const logger = require("../utils/logger");
const { ProviderError } = require("../utils/errors");

class TelegramProvider {
  constructor(options = {}) {
    this.enabled = options.enabled !== undefined ? options.enabled : telegramConfig.enabled;
    this.fetch = options.fetch || globalThis.fetch;
    this.timeoutMs = options.timeoutMs || env.providerTimeoutMs;
  }

  async send({ chatId, text, requestId }) {
    if (!this.enabled) {
      logger.info("Telegram provider is disabled. Dry run completed.", { requestId, chars: text ? text.length : 0 });
      return { provider: "telegram", dryRun: true };
    }

    let response;
    try {
      // the bot token is part of the URL: never log the URL or the raw error
      response = await this.fetch(`${telegramConfig.apiBaseUrl}/bot${telegramConfig.botToken}/sendMessage`, {
        method: "POST",
        headers: { "content-type": "application/json" },
        body: JSON.stringify({ chat_id: chatId, text }),
        signal: AbortSignal.timeout(this.timeoutMs)
      });
    } catch (error) {
      throw new ProviderError("Failed to reach Telegram", { reason: error.name });
    }
    if (!response.ok) {
      throw new ProviderError("Telegram rejected the message", { status: response.status });
    }
    const body = await response.json().catch(() => ({}));
    return { provider: "telegram", messageId: body.result ? body.result.message_id : null, ok: body.ok !== false };
  }
}

module.exports = TelegramProvider;
