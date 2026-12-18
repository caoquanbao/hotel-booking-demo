const { escapeHtml, safeUrl } = require("../../utils/html");

module.exports = function buildVerifyEmailTemplate({ recipient, payload }) {
  const name = recipient.name || "User";
  const link = safeUrl(payload.verificationLink);

  return {
    subject: "Verify your email address",
    text: `Hello ${name}, please verify your email using this link: ${link}. This link expires in ${payload.expiredInMinutes} minutes.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>Please verify your email address by clicking the link below:</p>
      <p><a href="${escapeHtml(link)}">${escapeHtml(link)}</a></p>
      <p>This link expires in <strong>${escapeHtml(payload.expiredInMinutes)} minutes</strong>.</p>
    `
  };
};
