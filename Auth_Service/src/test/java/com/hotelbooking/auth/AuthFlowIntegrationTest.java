package com.hotelbooking.auth;

import com.hotelbooking.auth.dev.DevSeedRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * End-to-end security regression tests of the Auth service over real HTTP against MySQL/Redis/RabbitMQ containers.
 * Each test uses its own e-mail address and its own client IP (X-Forwarded-For through Tomcat's RemoteIpValve), so
 * tests do not share rate-limit buckets.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(TestInfrastructure.class)
@ExtendWith(OutputCaptureExtension.class)
class AuthFlowIntegrationTest {

    static final String PASSWORD = "Str0ng!Passw0rd";

    @LocalServerPort
    int port;
    @Autowired
    JdbcTemplate jdbc;
    @Autowired
    JsonMapper json;
    @Autowired
    PasswordEncoder passwordEncoder;
    @Autowired
    ApplicationContext context;

    final HttpClient http = HttpClient.newHttpClient();

    // ---------------------------------------------------------------- registration & verification

    @Test
    void openApiDocumentDescribesThePublicContract() throws Exception {
        Res docs = get("/v3/api-docs", null, "203.0.113.250");
        assertThat(docs.status()).isEqualTo(200);
        assertThat(docs.body().get("paths").propertyNames()).contains("/api/auth/register", "/api/auth/login",
                "/api/auth/verify-otp", "/api/auth/refresh", "/api/auth/logout", "/api/users/change-password");
    }

    @Test
    void registerVerifyEmailThenLogin() throws Exception {
        String ip = ip();
        String email = email("reg");
        assertThat(post("/api/auth/register", Map.of("email", email, "password", PASSWORD), null, ip).statusCode()).isEqualTo(201);

        Res beforeVerify = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(beforeVerify.status).isEqualTo(403);
        assertThat(beforeVerify.body.get("code").asString()).isEqualTo("EMAIL_NOT_VERIFIED");

        String link = latestEmailPayload(email, "VERIFY_EMAIL").get("verificationLink").asString();
        String token = link.substring(link.indexOf("token=") + 6);
        assertThat(get("/api/auth/verify-email?token=" + token, null, ip).status).isEqualTo(200);
        assertThat(get("/api/auth/verify-email?token=" + token, null, ip).status).as("single use").isEqualTo(400);

        Res login = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(login.status).isEqualTo(200);
        Res me = get("/api/users/me", login.body.get("accessToken").asString(), ip);
        assertThat(me.status).isEqualTo(200);
        assertThat(me.body.get("email").asString()).isEqualTo(email);
        assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE event_type='auth.user.registered' AND aggregate_id=?",
                me.body.get("id").asString())).isEqualTo(1);
    }

    @Test
    void duplicateAndWeakPasswordsAreRejected() throws Exception {
        String ip = ip();
        String email = email("dup");
        assertThat(post("/api/auth/register", Map.of("email", email, "password", PASSWORD), null, ip).status).isEqualTo(201);
        Res dup = post("/api/auth/register", Map.of("email", email.toUpperCase(), "password", PASSWORD), null, ip);
        assertThat(dup.status).isEqualTo(409);
        Res weak = post("/api/auth/register", Map.of("email", email("weak"), "password", "password"), null, ip);
        assertThat(weak.status).isEqualTo(400);
    }

    // ---------------------------------------------------------------- brute force (SEC-06)

    @Test
    void passwordFailuresArePersistedAndLockTheAccount() throws Exception {
        String ip = ip();
        long id = createUser(email("lock"), "USER", "NORMAL");
        String email = emailOf(id);
        for (int i = 1; i <= 4; i++) {
            Res r = post("/api/auth/login", Map.of("email", email, "password", "Wrong!Pass1"), null, ip);
            assertThat(r.status).isEqualTo(401);
            assertThat(jdbc.queryForObject("SELECT failed_password_attempts FROM users WHERE id=?", Integer.class, id)).isEqualTo(i);
        }
        Res fifth = post("/api/auth/login", Map.of("email", email, "password", "Wrong!Pass1"), null, ip);
        assertThat(fifth.status).isEqualTo(423);
        Map<String, Object> row = jdbc.queryForMap("SELECT auth_status, lock_until FROM users WHERE id=?", id);
        assertThat(row.get("auth_status")).isEqualTo("OTP_REQUIRED");
        assertThat(row.get("lock_until")).isNotNull();

        Res correctWhileLocked = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(correctWhileLocked.status).as("correct password is refused while locked").isEqualTo(423);
    }

    @Test
    void otpFailuresArePersistedAndTriggerCooldown() throws Exception {
        String ip = ip();
        long id = createUser(email("otp"), "USER", "OTP_REQUIRED");
        String email = emailOf(id);
        String challenge = otpChallenge(email, ip);
        String realCode = latestEmailPayload(email, "LOGIN_OTP").get("otp").asString();
        String wrong = realCode.equals("000000") ? "111111" : "000000";

        for (int i = 1; i <= 4; i++) {
            Res r = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", wrong), null, ip);
            assertThat(r.status).isEqualTo(401);
            assertThat(jdbc.queryForObject("SELECT failed_otp_attempts FROM users WHERE id=?", Integer.class, id))
                    .as("counter survives the failed request").isEqualTo(i);
        }
        Res fifth = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", wrong), null, ip);
        assertThat(fifth.status).isEqualTo(429);
        assertThat(fifth.body.get("code").asString()).isEqualTo("OTP_COOLDOWN");

        Res correctAfter = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", realCode), null, ip);
        assertThat(correctAfter.status).as("burned challenge cannot be used even with the right code").isNotEqualTo(200);
        Res loginDuringCooldown = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(loginDuringCooldown.status).isEqualTo(429);
    }

    @Test
    void correctOtpCompletesStepUpOnce() throws Exception {
        String ip = ip();
        long id = createUser(email("otpok"), "USER", "OTP_REQUIRED");
        String email = emailOf(id);
        String challenge = otpChallenge(email, ip);
        String code = latestEmailPayload(email, "LOGIN_OTP").get("otp").asString();

        Res ok = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", code), null, ip);
        assertThat(ok.status).isEqualTo(200);
        assertThat(ok.body.get("accessToken").asString()).isNotBlank();
        assertThat(jdbc.queryForObject("SELECT auth_status FROM users WHERE id=?", String.class, id)).isEqualTo("NORMAL");
        Res replay = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", code), null, ip);
        assertThat(replay.status).isEqualTo(401);
        assertThat(post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip).status).isEqualTo(200);
    }

    @Test
    void otpChallengeIsBoundToTheUser() throws Exception {
        String ip = ip();
        String a = emailOf(createUser(email("otpa"), "USER", "OTP_REQUIRED"));
        String b = emailOf(createUser(email("otpb"), "USER", "OTP_REQUIRED"));
        String challengeA = otpChallenge(a, ip);
        String codeA = latestEmailPayload(a, "LOGIN_OTP").get("otp").asString();
        Res cross = post("/api/auth/verify-otp", Map.of("email", b, "challengeId", challengeA, "otp", codeA), null, ip);
        assertThat(cross.status).isEqualTo(401);
    }

    @Test
    void loginIsRateLimitedPerEmail() throws Exception {
        String email = email("rl");
        int limited = 0;
        for (int i = 0; i < 12; i++) {
            // different IPs: the per-e-mail bucket (10 per window) must still trigger
            if (post("/api/auth/login", Map.of("email", email, "password", "Wrong!Pass1"), null, ip()).status == 429) {
                limited++;
            }
        }
        assertThat(limited).isEqualTo(2);
    }

    // ---------------------------------------------------------------- refresh tokens

    @Test
    void refreshRotatesAndReuseRevokesTheFamily() throws Exception {
        String ip = ip();
        String email = emailOf(createUser(email("rot"), "USER", "NORMAL"));
        JsonNode first = login(email, ip);
        String r1 = first.get("refreshToken").asString();

        Res rotated = post("/api/auth/refresh", Map.of("refreshToken", r1), null, ip);
        assertThat(rotated.status).isEqualTo(200);
        String r2 = rotated.body.get("refreshToken").asString();
        assertThat(r2).isNotEqualTo(r1);

        Res reuse = post("/api/auth/refresh", Map.of("refreshToken", r1), null, ip);
        assertThat(reuse.status).isEqualTo(401);
        Res afterReuse = post("/api/auth/refresh", Map.of("refreshToken", r2), null, ip);
        assertThat(afterReuse.status).as("reuse detection revokes the whole family").isEqualTo(401);
    }

    @Test
    void concurrentRefreshWithTheSameTokenSucceedsOnce() throws Exception {
        String ip = ip();
        String email = emailOf(createUser(email("race"), "USER", "NORMAL"));
        String refresh = login(email, ip).get("refreshToken").asString();
        int threads = 10;
        CountDownLatch start = new CountDownLatch(1);
        AtomicInteger ok = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(threads)) {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    if (post("/api/auth/refresh", Map.of("refreshToken", refresh), null, ip).status == 200) {
                        ok.incrementAndGet();
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> f : futures) {
                f.get();
            }
        }
        assertThat(ok.get()).isEqualTo(1);
    }

    // ---------------------------------------------------------------- logout (SEC-03) and revocation

    @Test
    void logoutRequiresAuthenticationAndCannotRevokeAnotherUsersSession() throws Exception {
        String ip = ip();
        JsonNode alice = login(emailOf(createUser(email("alice"), "USER", "NORMAL")), ip);
        JsonNode bob = login(emailOf(createUser(email("bob"), "USER", "NORMAL")), ip);

        assertThat(post("/api/auth/logout", Map.of("refreshToken", bob.get("refreshToken").asString()), null, ip).status)
                .isEqualTo(401);
        Res aliceTriesBob = post("/api/auth/logout", Map.of("refreshToken", bob.get("refreshToken").asString()),
                alice.get("accessToken").asString(), ip);
        assertThat(aliceTriesBob.status).isEqualTo(200);
        assertThat(post("/api/auth/refresh", Map.of("refreshToken", bob.get("refreshToken").asString()), null, ip).status)
                .as("Bob's session is untouched").isEqualTo(200);

        assertThat(post("/api/auth/logout", Map.of("refreshToken", alice.get("refreshToken").asString()),
                alice.get("accessToken").asString(), ip).status).isEqualTo(200);
        assertThat(post("/api/auth/refresh", Map.of("refreshToken", alice.get("refreshToken").asString()), null, ip).status)
                .isEqualTo(401);
    }

    @Test
    void logoutAllSessionsRevokesAccessTokensImmediately() throws Exception {
        String ip = ip();
        String email = emailOf(createUser(email("all"), "USER", "NORMAL"));
        JsonNode phone = login(email, ip);
        JsonNode laptop = login(email, ip);
        assertThat(post("/api/auth/logout", Map.of("allSessions", true), laptop.get("accessToken").asString(), ip).status).isEqualTo(200);
        assertThat(get("/api/users/me", phone.get("accessToken").asString(), ip).status).isEqualTo(401);
        assertThat(post("/api/auth/refresh", Map.of("refreshToken", phone.get("refreshToken").asString()), null, ip).status).isEqualTo(401);
    }

    @Test
    void passwordChangeRevokesExistingAccessAndRefreshTokens() throws Exception {
        String ip = ip();
        String email = emailOf(createUser(email("chg"), "USER", "NORMAL"));
        JsonNode tokens = login(email, ip);
        String access = tokens.get("accessToken").asString();
        Res change = post("/api/users/change-password", Map.of("oldPassword", PASSWORD, "newPassword", "N3w!Passw0rd"), access, ip);
        assertThat(change.status).isEqualTo(200);
        assertThat(get("/api/users/me", access, ip).status).as("token version bumped").isEqualTo(401);
        assertThat(post("/api/auth/refresh", Map.of("refreshToken", tokens.get("refreshToken").asString()), null, ip).status).isEqualTo(401);
        assertThat(post("/api/auth/login", Map.of("email", email, "password", "N3w!Passw0rd"), null, ip).status).isEqualTo(200);
    }

    @Test
    void passwordResetIsSilentForUnknownEmailAndSingleUse() throws Exception {
        String ip = ip();
        String unknown = email("nobody");
        assertThat(post("/api/auth/forgot-password", Map.of("email", unknown), null, ip).status).isEqualTo(202);
        assertThat(count("SELECT COUNT(*) FROM outbox_events WHERE JSON_UNQUOTE(JSON_EXTRACT(payload,'$.payload.recipient.email'))=?", unknown)).isZero();

        String email = emailOf(createUser(email("reset"), "USER", "NORMAL"));
        String oldRefresh = login(email, ip).get("refreshToken").asString();
        assertThat(post("/api/auth/forgot-password", Map.of("email", email), null, ip).status).isEqualTo(202);
        JsonNode payload = latestEmailPayload(email, "RESET_PASSWORD");
        String link = payload.get("resetLink").asString();
        String token = link.substring(link.indexOf("token=") + 6);
        assertThat(post("/api/auth/reset-password", Map.of("token", token, "newPassword", "R3set!Passw0rd"), null, ip).status).isEqualTo(200);
        assertThat(post("/api/auth/reset-password", Map.of("token", token, "newPassword", "Other!Passw0rd1"), null, ip).status).isEqualTo(400);
        assertThat(post("/api/auth/refresh", Map.of("refreshToken", oldRefresh), null, ip).status).isEqualTo(401);
        assertThat(post("/api/auth/login", Map.of("email", email, "password", "R3set!Passw0rd"), null, ip).status).isEqualTo(200);
    }

    // ---------------------------------------------------------------- tokens, JWKS, service clients

    @Test
    void accessTokenHasExpectedClaimsAndJwksIsPublished() throws Exception {
        String ip = ip();
        long id = createUser(email("claims"), "OWNER", "NORMAL");
        String access = login(emailOf(id), ip).get("accessToken").asString();
        JsonNode header = json.readTree(Base64.getUrlDecoder().decode(access.split("\\.")[0]));
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(access.split("\\.")[1]));
        assertThat(header.get("alg").asString()).isEqualTo("RS256");
        assertThat(claims.get("iss").asString()).isEqualTo("hotel-booking-auth");
        assertThat(claims.get("aud").toString()).contains("hotel-booking-api");
        assertThat(claims.get("sub").asString()).isEqualTo(Long.toString(id));
        assertThat(claims.get("roles").toString()).contains("OWNER");
        assertThat(claims.get("typ").asString()).isEqualTo("access");

        Res jwks = get("/.well-known/jwks.json", null, ip);
        assertThat(jwks.status).isEqualTo(200);
        JsonNode key = jwks.body.get("keys").get(0);
        assertThat(key.get("kid").asString()).isEqualTo(header.get("kid").asString());
        assertThat(key.has("d")).as("private part never published").isFalse();
    }

    @Test
    void tamperedOrForeignTokensAreRejected() throws Exception {
        String ip = ip();
        String access = login(emailOf(createUser(email("tamper"), "USER", "NORMAL")), ip).get("accessToken").asString();
        String[] parts = access.split("\\.");
        String forgedClaims = Base64.getUrlEncoder().withoutPadding().encodeToString(
                new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
                        .replace("\"USER\"", "\"ADMIN\"").getBytes(StandardCharsets.UTF_8));
        assertThat(get("/api/users/me", parts[0] + "." + forgedClaims + "." + parts[2], ip).status).isEqualTo(401);
        assertThat(get("/api/users/me", parts[0] + "." + parts[1] + ".", ip).status).isEqualTo(401);
        assertThat(get("/actuator/metrics", access, ip).status).as("USER cannot read metrics").isEqualTo(403);
    }

    @Test
    void clientCredentialsGrant() throws Exception {
        String ip = ip();
        Res ok = token("booking-service", "test-booking-client-secret-123456", ip);
        assertThat(ok.status).isEqualTo(200);
        String serviceToken = ok.body.get("access_token").asString();
        JsonNode claims = json.readTree(Base64.getUrlDecoder().decode(serviceToken.split("\\.")[1]));
        assertThat(claims.get("aud").toString()).contains("hotel-booking-internal");
        assertThat(claims.get("scope").asString()).isEqualTo("notifications.send");
        assertThat(claims.get("typ").asString()).isEqualTo("service");

        assertThat(token("booking-service", "wrong-secret-wrong-secret-000", ip).status).isEqualTo(401);
        assertThat(token("unknown", "test-booking-client-secret-123456", ip).status).isEqualTo(401);
        assertThat(get("/api/users/me", serviceToken, ip).status).as("service token is not a user token").isEqualTo(401);
    }

    // ---------------------------------------------------------------- profile safety & logging (SEC-07, invariant 12)

    @Test
    void devSeedIsNotActiveOutsideDevProfile() {
        assertThat(context.getBeanNamesForType(DevSeedRunner.class)).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM users WHERE email='admin@test.com'", null)).isZero();
    }

    @Test
    void secretsAreNotLogged(CapturedOutput output) throws Exception {
        String ip = ip();
        String email = emailOf(createUser(email("log"), "USER", "OTP_REQUIRED"));
        String challenge = otpChallenge(email, ip);
        String code = latestEmailPayload(email, "LOGIN_OTP").get("otp").asString();
        JsonNode tokens = post("/api/auth/verify-otp", Map.of("email", email, "challengeId", challenge, "otp", code), null, ip).body;
        post("/api/auth/login", Map.of("email", email, "password", "Wrong!Pass1"), null, ip);

        assertThat(output.getAll())
                .doesNotContain(tokens.get("accessToken").asString())
                .doesNotContain(tokens.get("refreshToken").asString())
                .doesNotContain(challenge)
                .doesNotContain(PASSWORD)
                .doesNotContain("Wrong!Pass1");
    }

    // ---------------------------------------------------------------- helpers

    record Res(int status, JsonNode body) {
        int statusCode() {
            return status;
        }
    }

    private static final AtomicInteger IP_SEQ = new AtomicInteger(1);

    static String ip() {
        int n = IP_SEQ.getAndIncrement();
        return "203.0." + (n / 250) + "." + (n % 250 + 1);
    }

    static String email(String prefix) {
        return prefix + "-" + UUID.randomUUID().toString().substring(0, 8) + "@example.com";
    }

    long createUser(String email, String role, String authStatus) {
        jdbc.update("""
                INSERT INTO users (email, password_hash, provider, role, email_verified, auth_status)
                VALUES (?, ?, 'LOCAL', ?, TRUE, ?)""", email, passwordEncoder.encode(PASSWORD), role, authStatus);
        return jdbc.queryForObject("SELECT id FROM users WHERE email=?", Long.class, email);
    }

    String emailOf(long id) {
        return jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, id);
    }

    long count(String sql, Object arg) {
        Long c = arg == null ? jdbc.queryForObject(sql, Long.class) : jdbc.queryForObject(sql, Long.class, arg);
        return c == null ? 0 : c;
    }

    JsonNode latestEmailPayload(String email, String type) {
        String envelope = jdbc.queryForObject("""
                SELECT payload FROM outbox_events
                WHERE event_type='notification.requested'
                  AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.payload.recipient.email'))=?
                  AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.payload.type'))=?
                ORDER BY created_at DESC, id DESC LIMIT 1""", String.class, email, type);
        return json.readTree(envelope).get("payload").get("payload");
    }

    String otpChallenge(String email, String ip) throws Exception {
        Res r = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(r.status).isEqualTo(403);
        assertThat(r.body.get("code").asString()).isEqualTo("OTP_REQUIRED");
        return r.body.get("details").get("challengeId").asString();
    }

    JsonNode login(String email, String ip) throws Exception {
        Res r = post("/api/auth/login", Map.of("email", email, "password", PASSWORD), null, ip);
        assertThat(r.status).as("login %s: %s", email, r.body).isEqualTo(200);
        return r.body;
    }

    Res token(String clientId, String secret, String ip) throws Exception {
        String basic = Base64.getEncoder().encodeToString((clientId + ":" + secret).getBytes(StandardCharsets.UTF_8));
        HttpRequest request = HttpRequest.newBuilder(uri("/api/auth/oauth2/token"))
                .header("Authorization", "Basic " + basic)
                .header("Content-Type", "application/x-www-form-urlencoded")
                .header("X-Forwarded-For", ip)
                .POST(HttpRequest.BodyPublishers.ofString("grant_type=client_credentials")).build();
        return send(request);
    }

    Res post(String path, Object body, String bearer, String ip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path))
                .header("Content-Type", "application/json")
                .header("X-Forwarded-For", ip)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return send(b.build());
    }

    Res get(String path, String bearer, String ip) throws Exception {
        HttpRequest.Builder b = HttpRequest.newBuilder(uri(path)).header("X-Forwarded-For", ip).GET();
        if (bearer != null) {
            b.header("Authorization", "Bearer " + bearer);
        }
        return send(b.build());
    }

    Res send(HttpRequest request) throws Exception {
        HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode body = response.body() == null || response.body().isBlank() ? json.createObjectNode() : json.readTree(response.body());
        return new Res(response.statusCode(), body);
    }

    URI uri(String path) {
        return URI.create("http://localhost:" + port + path);
    }
}
