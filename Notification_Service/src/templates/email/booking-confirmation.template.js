const { escapeHtml, oneLine } = require("../../utils/html");

module.exports = function buildBookingConfirmationTemplate({ recipient, payload }) {
  const name = recipient.name || "Customer";

  return {
    subject: oneLine(`Booking confirmed: ${payload.bookingCode}`),
    text: `Hello ${name}, your booking ${payload.bookingCode} at ${payload.hotelName} is confirmed from ${payload.checkInDate} to ${payload.checkOutDate}.`,
    html: `
      <p>Hello ${escapeHtml(name)},</p>
      <p>Your booking <strong>${escapeHtml(payload.bookingCode)}</strong> has been confirmed.</p>
      <p>Hotel: ${escapeHtml(payload.hotelName)}</p>
      <p>Stay: ${escapeHtml(payload.checkInDate)} to ${escapeHtml(payload.checkOutDate)}</p>
      <p>Total amount: ${escapeHtml(payload.totalAmount)}</p>
    `
  };
};
