package com.hotelbooking.renter;

import com.hotelbooking.renter.ads.AuctionPricing;
import com.hotelbooking.renter.config.ProductionSafetyGuard;
import com.hotelbooking.renter.config.RenterProperties;
import com.hotelbooking.renter.kyc.CccdValidator;
import com.hotelbooking.renter.kyc.KycCrypto;
import com.hotelbooking.renter.kyc.MstValidator;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.Base64;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class UnitRulesTest {

    private static final double K = 0.002;
    private static final double MEDIAN = 3000;
    private static final BigDecimal FLOOR = new BigDecimal("1000");

    @Test
    void gspPriceIsTheSmallestBidThatKeepsThePosition() {
        double qWinner = 0.9, qNext = 0.7;
        BigDecimal winnerBid = new BigDecimal("5000");
        double nextRank = AuctionPricing.normBid(3500, MEDIAN, K) * qNext;
        assertThat(AuctionPricing.normBid(5000, MEDIAN, K) * qWinner).isGreaterThan(nextRank);

        BigDecimal price = AuctionPricing.clickPrice(nextRank, qWinner, winnerBid, MEDIAN, K, FLOOR);
        assertThat(price.scale()).isEqualTo(2);
        assertThat(price).isGreaterThan(FLOOR).isLessThan(winnerBid);
        // at the price the winner still ranks at or above the next ad; one VND less and it would not
        assertThat(AuctionPricing.normBid(price.doubleValue(), MEDIAN, K) * qWinner).isGreaterThanOrEqualTo(nextRank);
        assertThat(AuctionPricing.normBid(price.doubleValue() - 1, MEDIAN, K) * qWinner).isLessThan(nextRank);
    }

    @Test
    void priceIsClampedBetweenFloorAndOwnBid() {
        assertThat(AuctionPricing.clickPrice(0, 1, new BigDecimal("4000"), MEDIAN, K, FLOOR)).isEqualByComparingTo("1000");
        assertThat(AuctionPricing.clickPrice(0.0001, 1, new BigDecimal("4000"), MEDIAN, K, FLOOR)).isEqualByComparingTo("1000");
        assertThat(AuctionPricing.clickPrice(0.99, 0.5, new BigDecimal("4000"), MEDIAN, K, FLOOR)).isEqualByComparingTo("4000");
        assertThat(AuctionPricing.quality(0, 0, 3.0)).isEqualTo(0.6);   // unrated hotel: neutral prior
        assertThat(AuctionPricing.quality(0.2, 10, 3.0)).isEqualTo(0.1);
        assertThat(AuctionPricing.quality(5, 10, 3.0)).isEqualTo(1.0);
    }

    @Test
    void documentValidators() {
        CccdValidator cccd = new CccdValidator();
        assertThat(cccd.isValid("001099012345")).isTrue();
        assertThat(cccd.isValid("999099012345")).isFalse();   // unknown province
        assertThat(cccd.isValid("00109901234")).isFalse();
        assertThat(cccd.isValid("001399012345")).isFalse();   // born 2099
        MstValidator mst = new MstValidator();
        assertThat(mst.isValid("0100109106")).isTrue();
        assertThat(mst.isValid("0100109106-001")).isTrue();
        assertThat(mst.isValid("0100109107")).isFalse();
    }

    @Test
    void kycCryptoRoundTripsAndDetectsTampering() {
        RenterProperties props = new RenterProperties();
        props.getKyc().setEncryptionKey(Base64.getEncoder().encodeToString(new byte[32]));
        KycCrypto crypto = new KycCrypto(props);
        String a = crypto.encrypt("0123456789");
        assertThat(a).isNotEqualTo(crypto.encrypt("0123456789"));       // random IV
        assertThat(crypto.decrypt(a)).isEqualTo("0123456789");
        char[] chars = a.toCharArray();
        chars[10] = chars[10] == 'A' ? 'B' : 'A';
        assertThatThrownBy(() -> crypto.decrypt(new String(chars))).isInstanceOf(IllegalStateException.class);
        assertThat(KycCrypto.mask("0123456789012")).isEqualTo("****9012");

        props.getKyc().setEncryptionKey(Base64.getEncoder().encodeToString(new byte[16]));
        assertThatThrownBy(() -> new KycCrypto(props)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void prodRefusesSimulators() {
        RenterProperties p = new RenterProperties();
        p.getKyc().setEncryptionKey("x");
        p.getPayout().setTransferMode(RenterProperties.Payout.TransferMode.SIMULATED);
        assertThatThrownBy(() -> ProductionSafetyGuard.check(p)).hasMessageContaining("SIMULATED");
        p.getPayout().setTransferMode(RenterProperties.Payout.TransferMode.MANUAL);
        p.getKyc().setBankVerificationMode(RenterProperties.Kyc.BankVerificationMode.MOCK);
        assertThatThrownBy(() -> ProductionSafetyGuard.check(p)).hasMessageContaining("MOCK");
        p.getKyc().setBankVerificationMode(RenterProperties.Kyc.BankVerificationMode.MANUAL);
        p.getKyc().setEncryptionKey(" ");
        assertThatThrownBy(() -> ProductionSafetyGuard.check(p)).hasMessageContaining("KYC_ENCRYPTION_KEY");
        p.getKyc().setEncryptionKey("x");
        ProductionSafetyGuard.check(p);
    }
}
