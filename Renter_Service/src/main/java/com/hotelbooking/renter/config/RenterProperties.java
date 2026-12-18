package com.hotelbooking.renter.config;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.ZoneId;

@Validated
@ConfigurationProperties(prefix = "renter")
public class RenterProperties {

    /** Business time zone (payout cut-off, "today"). */
    private ZoneId zone = ZoneId.of("Asia/Ho_Chi_Minh");
    private final Ads ads = new Ads();
    private final Payout payout = new Payout();
    private final Kyc kyc = new Kyc();

    public ZoneId getZone() { return zone; }
    public void setZone(ZoneId zone) { this.zone = zone; }
    public Ads getAds() { return ads; }
    public Payout getPayout() { return payout; }
    public Kyc getKyc() { return kyc; }

    public static class Ads {
        /** Reserve price per click (VND); also the minimum bid. */
        @DecimalMin("1")
        private BigDecimal floorPrice = BigDecimal.valueOf(1000);
        /** Median bid used by the bid normalisation when a city has no aggregated statistics. */
        private double defaultMedianBid = 3000d;
        /** Steepness of the logistic bid normalisation (original value). */
        private double sigmoidK = 0.002d;
        /** Rating assumed for hotels that have no reviews yet (neutral prior, 1..5). */
        private double unratedHotelRating = 3.0d;
        @Min(1)
        @Max(10)
        private int defaultTopN = 3;
        @Min(1)
        @Max(20)
        private int maxTopN = 10;
        /** How long an impression token can be clicked. */
        private Duration impressionTtl = Duration.ofMinutes(30);
        /** Window used to compute the click-through rate in statistics. */
        private Duration ctrWindow = Duration.ofDays(30);
        private double defaultCtr = 0.05d;

        public BigDecimal getFloorPrice() { return floorPrice; }
        public void setFloorPrice(BigDecimal floorPrice) { this.floorPrice = floorPrice; }
        public double getDefaultMedianBid() { return defaultMedianBid; }
        public void setDefaultMedianBid(double v) { this.defaultMedianBid = v; }
        public double getSigmoidK() { return sigmoidK; }
        public void setSigmoidK(double sigmoidK) { this.sigmoidK = sigmoidK; }
        public double getUnratedHotelRating() { return unratedHotelRating; }
        public void setUnratedHotelRating(double v) { this.unratedHotelRating = v; }
        public int getDefaultTopN() { return defaultTopN; }
        public void setDefaultTopN(int defaultTopN) { this.defaultTopN = defaultTopN; }
        public int getMaxTopN() { return maxTopN; }
        public void setMaxTopN(int maxTopN) { this.maxTopN = maxTopN; }
        public Duration getImpressionTtl() { return impressionTtl; }
        public void setImpressionTtl(Duration impressionTtl) { this.impressionTtl = impressionTtl; }
        public Duration getCtrWindow() { return ctrWindow; }
        public void setCtrWindow(Duration ctrWindow) { this.ctrWindow = ctrWindow; }
        public double getDefaultCtr() { return defaultCtr; }
        public void setDefaultCtr(double defaultCtr) { this.defaultCtr = defaultCtr; }
    }

    public static class Payout {
        public enum TransferMode { SIMULATED, MANUAL }

        /** Only bookings whose check-out is at least this many days ago are paid (original rule: 7). */
        @Min(0)
        private int delayDays = 7;
        /** SIMULATED (dev/test only) marks payouts paid immediately; MANUAL leaves them PENDING for an operator. */
        private TransferMode transferMode = TransferMode.MANUAL;
        private boolean jobEnabled = true;

        public int getDelayDays() { return delayDays; }
        public void setDelayDays(int delayDays) { this.delayDays = delayDays; }
        public TransferMode getTransferMode() { return transferMode; }
        public void setTransferMode(TransferMode transferMode) { this.transferMode = transferMode; }
        public boolean isJobEnabled() { return jobEnabled; }
        public void setJobEnabled(boolean jobEnabled) { this.jobEnabled = jobEnabled; }
    }

    public static class Kyc {
        public enum BankVerificationMode { MOCK, MANUAL }

        /** Base64 of a 32-byte AES key used to encrypt identity and bank numbers. Required. */
        private String encryptionKey;
        /** MOCK (dev/test only) accepts any well-formed account; MANUAL leaves the bank step to an operator. */
        private BankVerificationMode bankVerificationMode = BankVerificationMode.MANUAL;
        private Duration bankTimeout = Duration.ofSeconds(2);
        private int bankMaxAttempts = 3;

        public String getEncryptionKey() { return encryptionKey; }
        public void setEncryptionKey(String encryptionKey) { this.encryptionKey = encryptionKey; }
        public BankVerificationMode getBankVerificationMode() { return bankVerificationMode; }
        public void setBankVerificationMode(BankVerificationMode m) { this.bankVerificationMode = m; }
        public Duration getBankTimeout() { return bankTimeout; }
        public void setBankTimeout(Duration bankTimeout) { this.bankTimeout = bankTimeout; }
        public int getBankMaxAttempts() { return bankMaxAttempts; }
        public void setBankMaxAttempts(int bankMaxAttempts) { this.bankMaxAttempts = bankMaxAttempts; }
    }
}
