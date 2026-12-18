package com.hotelbooking.common.scheduling;

import org.springframework.jdbc.core.JdbcTemplate;

import java.lang.management.ManagementFactory;
import java.time.Duration;

/**
 * Minimal lease lock on the {@code scheduler_locks} table so that only one instance runs a batch job at a time.
 * Uses database time to avoid clock skew between instances. The lease expires on its own if the holder crashes.
 */
public class DbLock {

    private final JdbcTemplate jdbcTemplate;
    private final String owner = ManagementFactory.getRuntimeMXBean().getName();

    public DbLock(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    public boolean tryLock(String name, Duration lease) {
        jdbcTemplate.update("INSERT IGNORE INTO scheduler_locks (name, locked_until, locked_by) VALUES (?, '1970-01-02', '')", name);
        int updated = jdbcTemplate.update("""
                UPDATE scheduler_locks SET locked_until = DATE_ADD(NOW(3), INTERVAL ? SECOND), locked_by = ?
                WHERE name = ? AND locked_until < NOW(3)
                """, lease.toSeconds(), owner, name);
        return updated == 1;
    }

    public void unlock(String name) {
        jdbcTemplate.update("UPDATE scheduler_locks SET locked_until = NOW(3) WHERE name = ? AND locked_by = ?", name, owner);
    }
}
