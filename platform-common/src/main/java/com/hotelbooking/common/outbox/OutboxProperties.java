package com.hotelbooking.common.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "platform.outbox")
public class OutboxProperties {

    /** Whether this instance runs the relay. */
    private boolean enabled = true;
    private int batchSize = 100;
    private int maxAttempts = 20;
    private Duration maxBackoff = Duration.ofMinutes(5);
    private Duration confirmTimeout = Duration.ofSeconds(5);
    private Duration retention = Duration.ofDays(7);
    /** Event types whose payload contains secrets (OTP, reset links); payload is redacted once the broker confirmed it. */
    private java.util.Set<String> redactAfterSend = java.util.Set.of("notification.requested");

    public boolean isEnabled() { return enabled; }
    public void setEnabled(boolean enabled) { this.enabled = enabled; }
    public int getBatchSize() { return batchSize; }
    public void setBatchSize(int batchSize) { this.batchSize = batchSize; }
    public int getMaxAttempts() { return maxAttempts; }
    public void setMaxAttempts(int maxAttempts) { this.maxAttempts = maxAttempts; }
    public Duration getMaxBackoff() { return maxBackoff; }
    public void setMaxBackoff(Duration maxBackoff) { this.maxBackoff = maxBackoff; }
    public Duration getConfirmTimeout() { return confirmTimeout; }
    public void setConfirmTimeout(Duration confirmTimeout) { this.confirmTimeout = confirmTimeout; }
    public java.util.Set<String> getRedactAfterSend() { return redactAfterSend; }
    public void setRedactAfterSend(java.util.Set<String> redactAfterSend) { this.redactAfterSend = redactAfterSend; }
    public Duration getRetention() { return retention; }
    public void setRetention(Duration retention) { this.retention = retention; }
}
