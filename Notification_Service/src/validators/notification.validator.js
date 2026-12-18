const { z } = require("zod");
const env = require("../config/env");
const { NOTIFICATION_TYPES } = require("../constants/notification-types");
const { CHANNELS, resolveChannelByType } = require("../constants/channels");

const typeEnum = z.enum(Object.values(NOTIFICATION_TYPES));
const text = (max = 500) => z.string().min(1).max(max);
const amount = z.union([z.string().max(64), z.number()]);
const id = z.union([z.string().max(64), z.number()]);

const recipientSchema = z
  .object({
    email: z.email().max(254).optional(),
    name: z.string().min(1).max(200).optional(),
    telegramChatId: z.string().min(1).max(64).optional()
  })
  .default({});

const metadataSchema = z
  .object({
    requestId: z.string().min(1).max(128).optional(),
    idempotencyKey: z.string().min(1).max(200).optional()
  })
  .optional()
  .default({});

const payloadByType = {
  [NOTIFICATION_TYPES.VERIFY_EMAIL]: z.object({
    verificationLink: z.url({ protocol: /^https?$/ }),
    expiredInMinutes: z.number().int().positive()
  }),
  [NOTIFICATION_TYPES.RESET_PASSWORD]: z.object({
    resetLink: z.url({ protocol: /^https?$/ }),
    expiredInMinutes: z.number().int().positive()
  }),
  [NOTIFICATION_TYPES.LOGIN_OTP]: z.object({
    otp: z.string().regex(/^\d{4,10}$/),
    expiredInMinutes: z.number().int().positive()
  }),
  [NOTIFICATION_TYPES.BOOKING_CONFIRMATION]: z.object({
    bookingCode: text(64),
    hotelName: text(255),
    checkInDate: text(32),
    checkOutDate: text(32),
    totalAmount: amount
  }),
  [NOTIFICATION_TYPES.PAYMENT_SUCCESS]: z.object({
    paymentCode: text(128),
    bookingCode: text(64),
    amount
  }),
  [NOTIFICATION_TYPES.BOOKING_CANCELLED]: z.object({
    bookingCode: text(64),
    reason: z.string().max(500).optional()
  }),
  [NOTIFICATION_TYPES.PAYMENT_FAILED]: z.object({
    bookingCode: text(64),
    paymentCode: text(128),
    amount,
    reason: z.string().max(500).optional()
  }),
  [NOTIFICATION_TYPES.REFUND_REQUIRED]: z.object({
    bookingCode: text(64),
    paymentCode: text(128),
    provider: z.string().max(32).optional(),
    amount,
    reason: z.string().max(500).optional()
  }),
  [NOTIFICATION_TYPES.SYSTEM_ERROR]: z.object({
    serviceName: text(100),
    errorCode: z.string().max(100).optional(),
    errorMessage: text(1000),
    occurredAt: z.string().max(64).optional()
  }),
  [NOTIFICATION_TYPES.RENTER_VERIFICATION_RESULT]: z.object({
    renterId: id,
    renterName: text(255),
    status: text(32),
    reason: z.string().max(500).nullable().optional()
  }),
  [NOTIFICATION_TYPES.INVENTORY_ABNORMAL]: z.object({
    hotelId: id,
    roomTypeId: id,
    date: text(32),
    availableRooms: z.number(),
    requestedRooms: z.number(),
    message: z.string().max(500).optional()
  })
};

const notificationSchema = z
  .object({
    type: typeEnum,
    recipient: recipientSchema,
    payload: z.record(z.string(), z.any()),
    metadata: metadataSchema
  })
  .superRefine((data, ctx) => {
    const payloadResult = payloadByType[data.type].safeParse(data.payload);

    if (!payloadResult.success) {
      ctx.addIssue({
        code: "custom",
        message: "Payload does not match notification type requirements",
        path: ["payload"]
      });
    }

    const channel = resolveChannelByType(data.type);

    if (channel === CHANNELS.EMAIL && !data.recipient.email) {
      ctx.addIssue({
        code: "custom",
        message: "Recipient email is required for email notifications",
        path: ["recipient", "email"]
      });
    }

    if (channel === CHANNELS.TELEGRAM && !data.recipient.telegramChatId && !env.telegramDefaultChatId && env.telegramEnabled) {
      ctx.addIssue({
        code: "custom",
        message: "telegramChatId is required when TELEGRAM_DEFAULT_CHAT_ID is not configured",
        path: ["recipient", "telegramChatId"]
      });
    }
  });

/** Field paths only: messages never echo payload values (they may contain links or codes). */
function describeIssues(error) {
  return error.issues.map((issue) => ({ path: issue.path.join("."), message: issue.message }));
}

module.exports = {
  notificationSchema,
  describeIssues
};
