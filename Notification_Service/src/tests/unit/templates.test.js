const TemplateService = require("../../services/template.service");
const { escapeHtml, safeUrl, oneLine, maskEmail } = require("../../utils/html");

const templates = new TemplateService();

describe("templates", () => {
  test("user-controlled values are HTML-escaped", () => {
    const t = templates.render({
      type: "BOOKING_CONFIRMATION",
      recipient: { name: "<img src=x onerror=alert(1)>" },
      payload: { bookingCode: "1", hotelName: "<script>alert(1)</script>", checkInDate: "a", checkOutDate: "b", totalAmount: "1" }
    });
    expect(t.html).not.toContain("<script>");
    expect(t.html).not.toContain("<img");
    expect(t.html).toContain("&lt;script&gt;alert(1)&lt;/script&gt;");
  });

  test("only http(s) links are rendered", () => {
    const t = templates.render({ type: "VERIFY_EMAIL", recipient: {}, payload: { verificationLink: "javascript:alert(1)", expiredInMinutes: 5 } });
    expect(t.html).not.toContain("javascript:");
    expect(safeUrl("https://example.com/v?t=a&b=c")).toBe("https://example.com/v?t=a&b=c");
    expect(escapeHtml(safeUrl("https://example.com/v?t=a&b=c"))).toBe("https://example.com/v?t=a&amp;b=c");
  });

  test("subjects cannot inject headers", () => {
    const t = templates.render({ type: "BOOKING_CANCELLED", recipient: {}, payload: { bookingCode: "1\r\nBcc: evil@example.com" } });
    expect(t.subject).not.toMatch(/[\r\n]/);
    expect(oneLine("a\nb")).toBe("a b");
  });

  test("REFUND_REQUIRED alert names the booking, payment and amount", () => {
    const t = templates.render({
      type: "REFUND_REQUIRED", recipient: {},
      payload: { bookingCode: "42", paymentCode: "MOMO-42-abc", provider: "MOMO", amount: "1200000", reason: "late payment" }
    });
    expect(t.text).toContain("Refund required");
    expect(t.text).toContain("MOMO-42-abc (MOMO)");
    expect(t.text).toContain("1200000");
  });

  test("LOGIN_OTP renders the code", () => {
    const t = templates.render({ type: "LOGIN_OTP", recipient: { name: "An" }, payload: { otp: "123456", expiredInMinutes: 5 } });
    expect(t.subject).toBe("Your sign-in code");
    expect(t.text).toContain("123456");
    expect(t.html).toContain("<strong>123456</strong>");
  });

  test("e-mail masking for logs", () => {
    expect(maskEmail("john@example.com")).toBe("j***@example.com");
  });
});
