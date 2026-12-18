package com.hotelbooking.auth.oauth;

import com.hotelbooking.auth.entity.AuthProvider;
import com.hotelbooking.auth.entity.Role;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.service.AccountService;
import com.hotelbooking.auth.service.AuthErrors;
import com.hotelbooking.auth.service.AuthService;
import com.hotelbooking.auth.service.ClientInfo;
import com.hotelbooking.auth.service.SecurityAuditService;
import com.hotelbooking.auth.util.SecureToken;
import com.hotelbooking.auth.util.TokenHash;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;

/**
 * Google sign-in. Accounts are matched by e-mail only when Google asserts {@code email_verified=true}; a new account is
 * created as a verified USER. Instead of putting tokens in the redirect URL, the browser receives a one-time code
 * (60 s, single use, stored hashed in Redis) that the frontend exchanges for tokens over POST.
 */
@Service
@org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(prefix = "auth.google", name = "enabled", havingValue = "true")
@RequiredArgsConstructor
public class GoogleLoginService {

    static final Duration CODE_TTL = Duration.ofSeconds(60);
    private static final String KEY_PREFIX = "auth:oauth2:code:";

    private final UserRepository userRepository;
    private final AccountService accountService;
    private final AuthService authService;
    private final SecurityAuditService auditService;
    private final StringRedisTemplate redis;

    @Transactional
    public User findOrCreate(String rawEmail, boolean emailVerified, ClientInfo client) {
        if (!emailVerified || rawEmail == null || rawEmail.isBlank()) {
            throw AuthErrors.emailNotVerified();
        }
        String email = AuthService.normalize(rawEmail);
        Optional<User> existing = userRepository.findByEmail(email);
        User user = existing.orElseGet(() -> {
            User created = userRepository.save(User.builder()
                    .email(email).provider(AuthProvider.GOOGLE).role(Role.USER).emailVerified(true).build());
            accountService.publishUserRegistered(created);
            auditService.log(created.getId(), SecurityEventType.REGISTERED, client, "provider=GOOGLE");
            return created;
        });
        if (user.isLocked(Instant.now())) {
            throw AuthErrors.accountLocked();
        }
        if (!user.isEmailVerified()) {
            // Google proved control of the mailbox.
            user.setEmailVerified(true);
        }
        auditService.log(user.getId(), SecurityEventType.OAUTH2_LOGIN, client, "provider=GOOGLE");
        return user;
    }

    public String issueExchangeCode(long userId) {
        String code = SecureToken.generate();
        redis.opsForValue().set(KEY_PREFIX + TokenHash.sha256Hex(code), Long.toString(userId), CODE_TTL);
        return code;
    }

    public com.hotelbooking.auth.dto.AuthResponse exchange(String code, ClientInfo client) {
        String userId = code == null ? null : redis.opsForValue().getAndDelete(KEY_PREFIX + TokenHash.sha256Hex(code));
        if (userId == null) {
            throw AuthErrors.invalidToken();
        }
        User user = userRepository.findById(Long.parseLong(userId)).orElseThrow(AuthErrors::invalidToken);
        if (user.isLocked(Instant.now())) {
            throw AuthErrors.accountLocked();
        }
        return authService.issueTokens(user, client);
    }
}
