const nodemailer = require("nodemailer");
const mailConfig = require("../config/mail.config");
const logger = require("../utils/logger");
const { ProviderError } = require("../utils/errors");
const { maskEmail } = require("../utils/html");

class GmailProvider {
  constructor() {
    this.enabled = mailConfig.enabled;
    this.transporter = this.enabled
      ? nodemailer.createTransport({
          host: mailConfig.host,
          port: mailConfig.port,
          secure: mailConfig.secure,
          auth: mailConfig.auth,
          connectionTimeout: 10000,
          greetingTimeout: 10000,
          socketTimeout: 20000
        })
      : null;
  }

  async send({ to, subject, text, html, requestId }) {
    if (!this.enabled) {
      logger.info("Email provider is disabled. Dry run completed.", {
        requestId,
        to: maskEmail(to)
      });

      return {
        provider: "gmail",
        dryRun: true,
        accepted: 1
      };
    }

    try {
      const info = await this.transporter.sendMail({
        from: mailConfig.from,
        to,
        subject,
        text,
        html
      });

      return {
        provider: "gmail",
        messageId: info.messageId,
        accepted: info.accepted ? info.accepted.length : 0
      };
    } catch (error) {
      throw new ProviderError("Failed to send email via SMTP provider", {
        code: error.code || null,
        responseCode: error.responseCode || null
      });
    }
  }
}

module.exports = GmailProvider;
