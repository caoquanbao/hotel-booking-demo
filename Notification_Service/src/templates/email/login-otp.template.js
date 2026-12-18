const { escapeHtml } = require("../../utils/html");

module.exports = function buildLoginOtpTemplate({ recipient, payload }) {
  const name = recipient.name || "User";

  return {
    subject: "Your sign-in code",
    text: `Hello ${name}, your sign-in code is ${payload.otp}. It expires in ${payload.expiredInMinutes} minutes. Never share this code.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>Your sign-in code is:</p>
      <p style="font-size:24px;letter-spacing:4px"><strong>${escapeHtml(payload.otp)}</strong></p>
      <p>It expires in <strong>${escapeHtml(payload.expiredInMinutes)} minutes</strong>. Never share this code with anyone.</p>
      <p>If you did not try to sign in, change your password.</p>
    `
  };
};
