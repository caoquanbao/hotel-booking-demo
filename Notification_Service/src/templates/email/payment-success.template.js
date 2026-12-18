const { escapeHtml, oneLine } = require("../../utils/html");

module.exports = function buildPaymentSuccessTemplate({ recipient, payload }) {
  const name = recipient.name || "Customer";

  return {
    subject: oneLine(`Payment successful: ${payload.paymentCode}`),
    text: `Hello ${name}, your payment ${payload.paymentCode} for booking ${payload.bookingCode} was successful.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>Your payment was successful.</p>
      <p>Payment code: <strong>${escapeHtml(payload.paymentCode)}</strong></p>
      <p>Booking code: <strong>${escapeHtml(payload.bookingCode)}</strong></p>
      <p>Amount: ${escapeHtml(payload.amount)}</p>
    `
  };
};
