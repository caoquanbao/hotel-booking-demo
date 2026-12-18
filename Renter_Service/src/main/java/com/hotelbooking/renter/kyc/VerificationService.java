package com.hotelbooking.renter.kyc;

import com.hotelbooking.common.notification.NotificationRequests;
import com.hotelbooking.common.security.CurrentUser;
import com.hotelbooking.common.web.ApiException;
import com.hotelbooking.renter.config.RenterProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * Partner (renter) verification: CCCD and tax code checks, then a bank-account name check. The user id always comes
 * from the access token. Numbers are encrypted at rest and only ever logged masked. The external bank call happens
 * outside any database transaction.
 */
@Service
public class VerificationService {

    private static final Logger log = LoggerFactory.getLogger(VerificationService.class);
    public static final String NOTIFICATION_TYPE = "RENTER_VERIFICATION_RESULT";

    public record VerifyRequest(String cccd, String mst, String bankCode, String bankAccount) {
    }

    public record VerificationResult(Long verificationId, String status, String accountHolderName, String reason,
                                     String cccdLast4, String bankAccountLast4) {
    }

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final CccdValidator cccd;
    private final MstValidator mst;
    private final KycCrypto crypto;
    private final ObjectProvider<BankVerificationClient> bankClient;
    private final NotificationRequests notifications;
    private final RenterProperties properties;

    public VerificationService(JdbcTemplate jdbc, PlatformTransactionManager txManager, CccdValidator cccd, MstValidator mst,
                               KycCrypto crypto, ObjectProvider<BankVerificationClient> bankClient,
                               NotificationRequests notifications, RenterProperties properties) {
        this.jdbc = jdbc;
        this.tx = new TransactionTemplate(txManager);
        this.cccd = cccd;
        this.mst = mst;
        this.crypto = crypto;
        this.bankClient = bankClient;
        this.notifications = notifications;
        this.properties = properties;
    }

    public VerificationResult verify(VerifyRequest request) {
        long userId = CurrentUser.id();
        String cccdNumber = request.cccd().trim();
        String mstNumber = request.mst().trim();
        String bankCode = request.bankCode().trim().toUpperCase();
        String account = request.bankAccount().trim();

        String status;
        String reason = null;
        if (!cccd.isValid(cccdNumber)) {
            status = "REJECTED";
            reason = "Invalid CCCD";
        } else if (!mst.isValid(mstNumber)) {
            status = "REJECTED";
            reason = "Invalid MST";
        } else {
            status = "MST_VALID";
        }
        final String firstStatus = status;
        final String firstReason = reason;
        long id = tx.execute(s -> {
            long newId = insert(userId, cccdNumber, mstNumber.length() > 14 ? mstNumber.substring(0, 14) : mstNumber, bankCode, account,
                    firstStatus, firstReason);
            if ("REJECTED".equals(firstStatus)) {
                notifyResult(newId, userId, null, firstStatus, firstReason);
            }
            return newId;
        });
        if ("REJECTED".equals(status)) {
            return result(id);
        }

        if (properties.getKyc().getBankVerificationMode() == RenterProperties.Kyc.BankVerificationMode.MANUAL) {
            log.info("Verification {} awaits manual bank-account review (account {})", id, KycCrypto.mask(account));
            return result(id);
        }
        BankVerificationClient.Result bank = verifyBankWithRetry(id, bankCode, account);
        tx.executeWithoutResult(s -> decide(id, userId, bank.valid(), bank.accountName(), bank.valid() ? null : "Invalid bank account"));
        return result(id);
    }

    /** Operator decision for the bank step (MANUAL mode, or after the bank API was unavailable). */
    public VerificationResult decide(long verificationId, boolean approved, String accountHolderName, String reason) {
        Long userId = jdbc.query("SELECT user_id FROM renter_verifications WHERE id = ?", (rs, i) -> rs.getLong(1), verificationId)
                .stream().findFirst().orElseThrow(() -> ApiException.notFound("VERIFICATION_NOT_FOUND", "Verification not found"));
        boolean changed = Boolean.TRUE.equals(tx.execute(s -> decide(verificationId, userId, approved, accountHolderName,
                approved ? null : (reason == null || reason.isBlank() ? "Rejected by operator" : reason))));
        if (!changed) {
            throw ApiException.conflict("INVALID_VERIFICATION_STATE", "Only a verification awaiting the bank check can be decided");
        }
        return result(verificationId);
    }

    public VerificationResult latestForCurrentUser() {
        List<Long> ids = jdbc.queryForList("SELECT id FROM renter_verifications WHERE user_id = ? ORDER BY id DESC LIMIT 1",
                Long.class, CurrentUser.id());
        if (ids.isEmpty()) {
            throw ApiException.notFound("VERIFICATION_NOT_FOUND", "No verification submitted yet");
        }
        return result(ids.getFirst());
    }

    private boolean decide(long id, long userId, boolean valid, String holder, String reason) {
        String status = valid ? "VERIFIED" : "REJECTED";
        int updated = jdbc.update("""
                UPDATE renter_verifications SET verification_status = ?, account_holder_name = ?, reason = ?, updated_at = ?
                WHERE id = ? AND verification_status = 'MST_VALID'""",
                status, valid ? holder : null, reason, Timestamp.from(Instant.now()), id);
        if (updated == 1) {
            notifyResult(id, userId, valid ? holder : null, status, valid ? "Renter verification completed successfully" : reason);
        }
        return updated == 1;
    }

    private BankVerificationClient.Result verifyBankWithRetry(long id, String bankCode, String account) {
        BankVerificationClient client = bankClient.getIfAvailable();
        if (client == null) {
            throw new IllegalStateException("No bank verification client configured");
        }
        RenterProperties.Kyc cfg = properties.getKyc();
        for (int attempt = 1; attempt <= cfg.getBankMaxAttempts(); attempt++) {
            try {
                return CompletableFuture.supplyAsync(() -> client.verifyAccount(bankCode, account))
                        .orTimeout(cfg.getBankTimeout().toMillis(), TimeUnit.MILLISECONDS)
                        .join();
            } catch (RuntimeException ex) {
                log.warn("Bank verification attempt {} failed for verification {} (bank {}, account {}): {}",
                        attempt, id, bankCode, KycCrypto.mask(account), ex.getClass().getSimpleName());
            }
        }
        throw new ApiException(HttpStatus.SERVICE_UNAVAILABLE, "BANK_VERIFICATION_UNAVAILABLE",
                "Bank verification is temporarily unavailable; the request is kept for review");
    }

    private void notifyResult(long verificationId, long userId, String holder, String status, String reason) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("renterId", userId);
        payload.put("renterName", holder == null || holder.isBlank() ? "Renter-" + userId : holder);
        payload.put("status", status);
        payload.put("reason", reason);
        notifications.opsAlert(NOTIFICATION_TYPE, "RenterVerification", String.valueOf(verificationId), payload,
                "renter-verification-" + verificationId + "-" + status);
    }

    private long insert(long userId, String cccdNumber, String mstNumber, String bankCode, String account, String status, String reason) {
        GeneratedKeyHolder key = new GeneratedKeyHolder();
        Timestamp now = Timestamp.from(Instant.now());
        jdbc.update(con -> {
            PreparedStatement ps = con.prepareStatement("""
                    INSERT INTO renter_verifications (user_id, cccd_encrypted, cccd_last4, mst_number, bank_code,
                        bank_account_encrypted, bank_account_last4, verification_status, reason, created_at, updated_at)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""", Statement.RETURN_GENERATED_KEYS);
            ps.setLong(1, userId);
            ps.setString(2, crypto.encrypt(cccdNumber));
            ps.setString(3, KycCrypto.last4(cccdNumber));
            ps.setString(4, mstNumber);
            ps.setString(5, bankCode.length() > 16 ? bankCode.substring(0, 16) : bankCode);
            ps.setString(6, crypto.encrypt(account));
            ps.setString(7, KycCrypto.last4(account));
            ps.setString(8, status);
            ps.setString(9, reason);
            ps.setTimestamp(10, now);
            ps.setTimestamp(11, now);
            return ps;
        }, key);
        return key.getKey().longValue();
    }

    private VerificationResult result(long id) {
        return jdbc.queryForObject("""
                SELECT id, verification_status, account_holder_name, reason, cccd_last4, bank_account_last4
                FROM renter_verifications WHERE id = ?""",
                (rs, i) -> new VerificationResult(rs.getLong(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getString(5), rs.getString(6)), id);
    }
}
