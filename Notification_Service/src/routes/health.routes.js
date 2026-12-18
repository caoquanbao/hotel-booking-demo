const express = require("express");
const { healthController } = require("../controllers/health.controller");

function createHealthRouter(readiness) {
  const router = express.Router();

  router.get("/", healthController);
  router.get("/live", (req, res) => res.json({ status: "UP" }));
  router.get("/ready", async (req, res) => {
    const result = readiness ? await readiness() : { ready: true, checks: {} };
    res.status(result.ready ? 200 : 503).json({ status: result.ready ? "UP" : "DOWN", checks: result.checks });
  });

  return router;
}

module.exports = createHealthRouter;
