package com.hotelbooking.renter;

import com.hotelbooking.renter.kyc.BankVerificationClient;
import com.hotelbooking.renter.kyc.KycCrypto;
import com.hotelbooking.renter.kyc.MockBankVerificationClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import tools.jackson.databind.JsonNode;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class KycIntegrationTest extends IntegrationTestBase {

    private static final String CCCD = "001099012345";
    private static final String MST = "0100109106";
    private static final String ACCOUNT = "0123456789012";

    @MockitoBean
    BankVerificationClient bank;
    @Autowired
    KycCrypto crypto;

    @BeforeEach
    void realisticBank() {
        MockBankVerificationClient sandbox = new MockBankVerificationClient();
        when(bank.verifyAccount(any(), any())).thenAnswer(inv -> sandbox.verifyAccount(inv.getArgument(0), inv.getArgument(1)));
    }

    private Map<String, Object> body(String cccd, String mst, String account) {
        Map<String, Object> b = new HashMap<>();
        b.put("userId", 1);                      // ignored: the user comes from the token
        b.put("cccd", cccd);
        b.put("mst", mst);
        b.put("bankCode", "VCB");
        b.put("bankAccount", account);
        return b;
    }

    private List<Map<String, Object>> notifications(long verificationId) {
        return jdbc.queryForList("""
                SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.payload.status')) AS status, CAST(payload AS CHAR) AS raw
                FROM outbox_events WHERE event_type = 'notification.requested' AND aggregate_id = ?
                  AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.payload.type')) = 'RENTER_VERIFICATION_RESULT'""", String.valueOf(verificationId));
    }

    @Test
    void verifiedPartnerIsStoredEncryptedForTheTokenUser() {
        long user = nextId();
        Res r = post("/renter/verify", body(CCCD, MST, ACCOUNT), userToken(user));
        assertThat(r.status()).as(r.body().toString()).isEqualTo(200);
        assertThat(r.body().get("status").asString()).isEqualTo("VERIFIED");
        assertThat(r.body().get("accountHolderName").asString()).isEqualTo("NGUYEN VAN A");
        assertThat(r.body().get("bankAccountLast4").asString()).isEqualTo("9012");
        long id = r.body().get("verificationId").asLong();

        Map<String, Object> row = jdbc.queryForMap("SELECT * FROM renter_verifications WHERE id = ?", id);
        assertThat(((Number) row.get("user_id")).longValue()).isEqualTo(user);
        String encCccd = (String) row.get("cccd_encrypted");
        String encAccount = (String) row.get("bank_account_encrypted");
        assertThat(encCccd).startsWith("v1:").doesNotContain(CCCD);
        assertThat(encAccount).startsWith("v1:").doesNotContain(ACCOUNT);
        assertThat(crypto.decrypt(encCccd)).isEqualTo(CCCD);
        assertThat(crypto.decrypt(encAccount)).isEqualTo(ACCOUNT);
        assertThat(row.get("cccd_last4")).isEqualTo("2345");

        List<Map<String, Object>> sent = notifications(id);
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst().get("status")).isEqualTo("VERIFIED");
        assertThat((String) sent.getFirst().get("raw")).doesNotContain(CCCD).doesNotContain(ACCOUNT);

        assertThat(get("/renter/verify", userToken(user)).body().get("verificationId").asLong()).isEqualTo(id);
        assertThat(get("/renter/verify", userToken(nextId())).status()).isEqualTo(404);
        assertThat(post("/renter/verify", body(CCCD, MST, ACCOUNT), null).status()).isEqualTo(401);
    }

    @Test
    void invalidDocumentsAreRejectedWithReason() {
        Res badCccd = post("/renter/verify", body("999099012345", MST, ACCOUNT), userToken(nextId()));
        assertThat(badCccd.body().get("status").asString()).isEqualTo("REJECTED");
        assertThat(badCccd.body().get("reason").asString()).isEqualTo("Invalid CCCD");
        assertThat(notifications(badCccd.body().get("verificationId").asLong())).hasSize(1);

        Res badMst = post("/renter/verify", body(CCCD, "0100109107", ACCOUNT), userToken(nextId()));
        assertThat(badMst.body().get("reason").asString()).isEqualTo("Invalid MST");

        Res badAccount = post("/renter/verify", body(CCCD, MST, "12ab"), userToken(nextId()));
        assertThat(badAccount.body().get("status").asString()).isEqualTo("REJECTED");
        assertThat(badAccount.body().get("reason").asString()).isEqualTo("Invalid bank account");
    }

    @Test
    void bankOutageKeepsTheRequestForReviewAndNeverLogsTheNumber(CapturedOutput output) {
        when(bank.verifyAccount(any(), any())).thenThrow(new IllegalStateException("bank down"));
        long user = nextId();
        Res r = post("/renter/verify", body(CCCD, MST, ACCOUNT), userToken(user));
        assertThat(r.status()).isEqualTo(503);
        assertThat(r.body().get("code").asString()).isEqualTo("BANK_VERIFICATION_UNAVAILABLE");
        JsonNode pending = get("/renter/verify", userToken(user)).body();
        assertThat(pending.get("status").asString()).isEqualTo("MST_VALID");
        assertThat(output.getAll()).contains("****9012").doesNotContain(ACCOUNT).doesNotContain(CCCD);

        long id = pending.get("verificationId").asLong();
        String decision = "/api/admin/renter-verifications/" + id + "/decision";
        Map<String, Object> approve = Map.of("approved", true, "accountHolderName", "TRAN THI B");
        assertThat(post(decision, approve, ownerToken(user)).status()).isEqualTo(403);
        JsonNode decided = post(decision, approve, adminToken()).body();
        assertThat(decided.get("status").asString()).isEqualTo("VERIFIED");
        assertThat(decided.get("accountHolderName").asString()).isEqualTo("TRAN THI B");
        assertThat(post(decision, Map.of("approved", false), adminToken()).status()).isEqualTo(409);   // decided once
        assertThat(notifications(id)).extracting(m -> m.get("status")).containsExactly("VERIFIED");
    }
}
