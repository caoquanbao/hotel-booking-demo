const { randomUUID } = require("crypto");

const SAFE_ID = /^[A-Za-z0-9._-]{1,64}$/;

function requestIdMiddleware(req, res, next) {
  const candidate = req.headers["x-correlation-id"] || req.headers["x-request-id"];
  const requestId = typeof candidate === "string" && SAFE_ID.test(candidate) ? candidate : randomUUID();

  req.requestId = requestId;
  res.setHeader("x-request-id", requestId);
  next();
}

module.exports = requestIdMiddleware;
