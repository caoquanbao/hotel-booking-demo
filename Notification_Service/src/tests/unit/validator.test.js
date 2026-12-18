const { notificationSchema } = require("../../validators/notification.validator");
const { bookingConfirmation, loginOtp } = require("../helpers/fixtures");

describe("notificationSchema", () => {
  test("accepts the payloads the Java services produce", () => {
    expect(notificationSchema.safeParse(bookingConfirmation()).success).toBe(true);
    expect(notificationSchema.safeParse(loginOtp()).success).toBe(true);
    // Renter: reason null on success; ops alerts have an empty recipient
    expect(notificationSchema.safeParse({
      type: "RENTER_VERIFICATION_RESULT", recipient: {},
      payload: { renterId: 5, renterName: "NGUYEN VAN A", status: "VERIFIED", reason: null },
      metadata: { idempotencyKey: "renter-verification-1-VERIFIED" }
    }).success).toBe(true);
    // Booking partner sync alert carries an extra requestId
    expect(notificationSchema.safeParse({
      type: "INVENTORY_ABNORMAL", recipient: {},
      payload: { hotelId: "HOTEL-001", roomTypeId: "RT-1", date: "2027-01-01", availableRooms: 1, requestedRooms: 3, message: "x", requestId: "r1" },
      metadata: { idempotencyKey: "inventory-abnormal-r1" }
    }).success).toBe(true);
    // Booking late-payment / cancel refund alert (amount as a plain decimal string)
    expect(notificationSchema.safeParse({
      type: "REFUND_REQUIRED", recipient: {},
      payload: { bookingCode: "42", paymentCode: "MOMO-42-abc", provider: "MOMO", amount: "1200000", reason: "booking was EXPIRED when payment arrived" },
      metadata: { idempotencyKey: "refund-required-MOMO-42-abc" }
    }).success).toBe(true);
  });

  test("rejects bad OTPs, non-http links, unknown types and missing e-mail", () => {
    const otp = loginOtp();
    otp.payload.otp = "12ab";
    expect(notificationSchema.safeParse(otp).success).toBe(false);
    expect(notificationSchema.safeParse({
      type: "VERIFY_EMAIL", recipient: { email: "a@example.com" },
      payload: { verificationLink: "javascript:alert(1)", expiredInMinutes: 5 }
    }).success).toBe(false);
    expect(notificationSchema.safeParse({ type: "NOPE", recipient: {}, payload: {} }).success).toBe(false);
    const noEmail = bookingConfirmation();
    delete noEmail.recipient.email;
    expect(notificationSchema.safeParse(noEmail).success).toBe(false);
  });
});
