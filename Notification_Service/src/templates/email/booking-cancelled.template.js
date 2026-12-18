const { escapeHtml, oneLine } = require("../../utils/html");

module.exports = function buildBookingCancelledTemplate({ recipient, payload }) {
  const name = recipient.name || "Customer";

  return {
    subject: oneLine(`Booking cancelled: ${payload.bookingCode}`),
    text: `Hello ${name}, your booking ${payload.bookingCode} has been cancelled. Reason: ${payload.reason || "N/A"}.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>Your booking <strong>${escapeHtml(payload.bookingCode)}</strong> has been cancelled.</p>
      <p>Reason: ${escapeHtml(payload.reason || "N/A")}</p>
      <p>If needed, please contact support for more details.</p>
    `
  };
};
