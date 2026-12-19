const express = require("express");
const requestIdMiddleware = require("./middlewares/request-id.middleware");
const errorMiddleware = require("./middlewares/error.middleware");
const serviceAuth = require("./middlewares/service-auth.middleware");
const createHealthRouter = require("./routes/health.routes");
const createNotificationRouter = require("./routes/notification.routes");
const { error } = require("./utils/api-response");
const { registry } = require("./utils/metrics");

/**
 * @param {object} deps
 * @param {object} deps.notificationService
 * @param {object|null} deps.verifier  JwtVerifier; null disables auth (only for local tooling, see HTTP_AUTH_ENABLED)
 * @param {Function} [deps.readiness] async () => ({ ready: boolean, checks: object })
 */
function createApp({ notificationService, verifier, readiness }) {
  const app = express();
  app.disable("x-powered-by");

  app.use(requestIdMiddleware);
  app.use(express.json({ limit: "64kb" }));

  app.use("/health", createHealthRouter(readiness));
  // Prometheus scrape endpoint; the service port is only reachable inside the compose network
  app.get("/metrics", async (req, res, next) => {
    try {
      res.set("Content-Type", registry.contentType);
      res.send(await registry.metrics());
    } catch (err) {
      next(err);
    }
  });
  const guards = verifier ? [serviceAuth(verifier)] : [];
  app.use("/api/notifications", ...guards, createNotificationRouter(notificationService));

  app.use((req, res) => res.status(404).json(error("Not found", { requestId: req.requestId })));
  app.use(errorMiddleware);

  return app;
}

module.exports = createApp;
