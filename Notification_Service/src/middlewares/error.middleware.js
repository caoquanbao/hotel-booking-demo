const logger = require("../utils/logger");
const { error } = require("../utils/api-response");

// eslint-disable-next-line no-unused-vars
function errorMiddleware(err, req, res, next) {
  const statusCode = err.statusCode || (err.type === "entity.parse.failed" ? 400 : 500);
  const expose = statusCode < 500;

  const log = statusCode >= 500 ? logger.error.bind(logger) : logger.warn.bind(logger);
  log(err.message, {
    requestId: req.requestId,
    path: req.originalUrl,
    method: req.method,
    statusCode,
    ...(statusCode >= 500 ? { stack: err.stack } : {})
  });

  res.status(statusCode).json(
    error(expose ? err.message : "Internal server error", {
      requestId: req.requestId,
      ...(expose && err.details ? { details: err.details } : {})
    })
  );
}

module.exports = errorMiddleware;
