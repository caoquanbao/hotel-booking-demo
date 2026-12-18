const { escapeHtml, safeUrl } = require("../../utils/html");

module.exports = function buildResetPasswordTemplate({ recipient, payload }) {
  const name = recipient.name || "User";
  const link = safeUrl(payload.resetLink);

  return {
    subject: "Reset your password",
    text: `Hello ${name}, reset your password here: ${link}. This link expires in ${payload.expiredInMinutes} minutes.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>You requested a password reset.</p>
      <p><a href="${escapeHtml(link)}">Reset password</a></p>
      <p>This link expires in <strong>${escapeHtml(payload.expiredInMinutes)} minutes</strong>.</p>
      <p>If you did not request this, you can ignore this e-mail.</p>
    `
  };
};
