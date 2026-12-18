const env = require("../config/env");

/**
 * Process-local store (tests, local runs without Redis). Not safe across instances or restarts.
 */
class MemoryIdempotencyStore {
  constructor() {
    this.map = new Map();
  }

  async setIfAbsent(key, value, ttlMs) {
    this.expire();
    if (this.map.has(key)) {
      return false;
    }
    this.map.set(key, { value, expiresAt: Date.now() + ttlMs });
    return true;
  }

  async get(key) {
    this.expire();
    const entry = this.map.get(key);
    return entry ? entry.value : null;
  }

  async set(key, value, ttlMs) {
    this.map.set(key, { value, expiresAt: Date.now() + ttlMs });
  }

  async delete(key) {
    this.map.delete(key);
  }

  async ping() {
    return true;
  }

  expire() {
    const now = Date.now();
    for (const [key, entry] of this.map.entries()) {
      if (entry.expiresAt <= now) {
        this.map.delete(key);
      }
    }
  }
}

/** Redis store: SET NX PX makes "first delivery wins" atomic across instances; survives restarts. */
class RedisIdempotencyStore {
  constructor(client, prefix = "notification:idem:") {
    this.client = client;
    this.prefix = prefix;
  }

  async setIfAbsent(key, value, ttlMs) {
    const result = await this.client.set(this.prefix + key, value, { NX: true, PX: ttlMs });
    return result === "OK";
  }

  async get(key) {
    return this.client.get(this.prefix + key);
  }

  async set(key, value, ttlMs) {
    await this.client.set(this.prefix + key, value, { PX: ttlMs });
  }

  async delete(key) {
    await this.client.del(this.prefix + key);
  }

  async ping() {
    return (await this.client.ping()) === "PONG";
  }
}

/**
 * At-most-once sending per idempotency key. A key is PROCESSING while a send is in flight (short TTL, so a crashed
 * worker does not block the key forever), COMPLETED for the retention period afterwards, and released on failure so
 * the message can be retried.
 */
class IdempotencyService {
  constructor(options = {}) {
    this.store = options.store || new MemoryIdempotencyStore();
    this.ttlMs = options.ttlMs || env.idempotencyTtlMs;
    this.processingTtlMs = options.processingTtlMs || env.idempotencyProcessingTtlMs;
  }

  async begin(key) {
    if (!key) {
      return { skipped: true };
    }
    const processing = JSON.stringify({ status: "PROCESSING", createdAt: new Date().toISOString() });
    if (await this.store.setIfAbsent(key, processing, this.processingTtlMs)) {
      return { duplicated: false };
    }
    const raw = await this.store.get(key);
    // the key expired between the two calls: treat as a fresh attempt
    if (raw === null) {
      return this.begin(key);
    }
    return { duplicated: true, record: JSON.parse(raw) };
  }

  async complete(key, result) {
    if (!key) {
      return;
    }
    await this.store.set(key, JSON.stringify({ status: "COMPLETED", completedAt: new Date().toISOString(), result }), this.ttlMs);
  }

  async fail(key) {
    if (!key) {
      return;
    }
    await this.store.delete(key);
  }

  async ping() {
    return this.store.ping();
  }
}

module.exports = IdempotencyService;
module.exports.MemoryIdempotencyStore = MemoryIdempotencyStore;
module.exports.RedisIdempotencyStore = RedisIdempotencyStore;
