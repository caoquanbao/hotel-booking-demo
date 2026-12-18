module.exports = function buildRefundRequiredTemplate({ payload }) {
  return {
    text: [
      "[ACTION] Refund required",
      `Booking: ${payload.bookingCode}`,
      `Payment: ${payload.paymentCode}${payload.provider ? ` (${payload.provider})` : ""}`,
      `Amount: ${payload.amount}`,
      `Reason: ${payload.reason || "Unknown"}`
    ].join("\n")
  };
};
