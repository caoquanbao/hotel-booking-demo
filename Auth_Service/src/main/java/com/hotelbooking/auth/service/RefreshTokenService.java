package com.hotelbooking.auth.service;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.RefreshToken;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.repository.RefreshTokenRepository;
import com.hotelbooking.auth.util.SecureToken;
import com.hotelbooking.auth.util.TokenHash;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Refresh-token rotation with reuse detection (AUDIT SEC-11).
 * <ul>
 *   <li>Each refresh locks the token row, revokes it with reason ROTATED and issues a successor in the same family.
 *       Concurrent refreshes of one token are serialised by the row lock: exactly one wins, the other sees a
 *       rotated token.</li>
 *   <li>Presenting a token that was already ROTATED means it was stolen or replayed: the whole family is revoked.</li>
 * </ul>
 */
@Service
@RequiredArgsConstructor
public class RefreshTokenService {

    private final RefreshTokenRepository repository;
    private final SecurityAuditService auditService;
    private final AuthProperties properties;

    public enum RotationStatus { ROTATED, INVALID, EXPIRED, REUSE_DETECTED, ACCOUNT_LOCKED }

    public record Rotation(RotationStatus status, User user, String newRawToken) {
    }

    @Transactional
    public String issue(User user, String familyId, ClientInfo client) {
        String raw = SecureToken.generate();
        Instant now = Instant.now();
        repository.save(RefreshToken.builder()
                .tokenHash(TokenHash.sha256Hex(raw))
                .user(user)
                .familyId(familyId == null ? UUID.randomUUID().toString() : familyId)
                .expiresAt(now.plus(properties.getRefreshTokenTtl()))
                .createdAt(now)
                .createdIp(client == null ? null : client.ip())
                .userAgent(client == null ? null : client.userAgent())
                .build());
        return raw;
    }

    @Transactional
    public Rotation rotate(String rawToken, ClientInfo client) {
        Instant now = Instant.now();
        Optional<RefreshToken> found = repository.findByTokenHashForUpdate(TokenHash.sha256Hex(rawToken));
        if (found.isEmpty()) {
            return new Rotation(RotationStatus.INVALID, null, null);
        }
        RefreshToken token = found.get();
        User user = token.getUser();
        if (token.isRevoked()) {
            if (RefreshToken.REASON_ROTATED.equals(token.getRevokedReason())) {
                repository.revokeFamily(token.getFamilyId(), RefreshToken.REASON_REUSE, now);
                auditService.log(user.getId(), SecurityEventType.REFRESH_REUSE_DETECTED, client, "family=" + token.getFamilyId());
                return new Rotation(RotationStatus.REUSE_DETECTED, user, null);
            }
            return new Rotation(RotationStatus.INVALID, user, null);
        }
        if (!token.getExpiresAt().isAfter(now)) {
            return new Rotation(RotationStatus.EXPIRED, user, null);
        }
        if (user.isLocked(now)) {
            return new Rotation(RotationStatus.ACCOUNT_LOCKED, user, null);
        }
        token.setRevokedAt(now);
        token.setRevokedReason(RefreshToken.REASON_ROTATED);
        String successor = issue(user, token.getFamilyId(), client);
        auditService.log(user.getId(), SecurityEventType.REFRESH_ROTATED, client, null);
        return new Rotation(RotationStatus.ROTATED, user, successor);
    }

    /** Revokes the family of the given token if it belongs to {@code userId}. Unknown or foreign tokens are ignored. */
    @Transactional
    public void revokeOwnFamily(String rawToken, long userId) {
        repository.findByTokenHash(TokenHash.sha256Hex(rawToken))
                .filter(t -> t.getUser().getId() == userId)
                .ifPresent(t -> repository.revokeFamily(t.getFamilyId(), RefreshToken.REASON_LOGOUT, Instant.now()));
    }

    @Transactional
    public void revokeAll(long userId, String reason) {
        repository.revokeAllForUser(userId, reason, Instant.now());
    }
}
