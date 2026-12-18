const HTML_ESCAPES = {
  "&": "&amp;",
  "<": "&lt;",
  ">": "&gt;",
  '"': "&quot;",
  "'": "&#39;"
};

/** Escapes a value for HTML text and attribute context. */
function escapeHtml(value) {
  if (value === undefined || value === null) {
    return "";
  }
  return String(value).replace(/[&<>"']/g, (ch) => HTML_ESCAPES[ch]);
}

/** Only http(s) links may be placed into an e-mail; anything else (javascript:, data:) becomes "#". */
function safeUrl(value) {
  try {
    const url = new URL(String(value));
    return url.protocol === "http:" || url.protocol === "https:" ? url.toString() : "#";
  } catch {
    return "#";
  }
}

/** Masks an e-mail address for logs: j***@example.com */
function maskEmail(value) {
  if (!value || typeof value !== "string" || !value.includes("@")) {
    return value ? "***" : value;
  }
  const [local, domain] = value.split("@");
  return `${local.slice(0, 1)}***@${domain}`;
}

/** Header-safe single line (no CR/LF), used for e-mail subjects. */
function oneLine(value) {
  return String(value === undefined || value === null ? "" : value).replace(/[\r\n]+/g, " ").slice(0, 200);
}

module.exports = { escapeHtml, safeUrl, maskEmail, oneLine };
