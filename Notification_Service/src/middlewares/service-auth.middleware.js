const logger = require("../utils/logger");
const { error } = require("../utils/api-response");

/**
 * Requires an Auth-issued service token (client credentials) on the internal HTTP API. Status codes follow RFC 6750:
 * 401 missing/invalid token, 403 valid token without the required scope.
 */
function serviceAuth(verifier) {
  return async function serviceAuthMiddleware(req, res, next) {
    const header = req.headers.authorization || "";
    if (!header.startsWith("Bearer ")) {
      res.setHeader("WWW-Authenticate", "Bearer");
      return res.status(401).json(error("Authentication required", { requestId: req.requestId }));
    }
    try {
      req.serviceClaims = await verifier.verify(header.slice(7).trim());
      return next();
    } catch (err) {
      const insufficient = err.message === "insufficient scope";
      logger.warn("Rejected service token", { requestId: req.requestId, reason: err.message });
      if (!insufficient) {
        res.setHeader("WWW-Authenticate", 'Bearer error="invalid_token"');
      }
      return res.status(insufficient ? 403 : 401).json(
        error(insufficient ? "Insufficient scope" : "Invalid token", { requestId: req.requestId })
      );
    }
  };
}

module.exports = serviceAuth;
