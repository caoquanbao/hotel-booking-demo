package com.hotelbooking.auth.service;

import com.hotelbooking.auth.entity.SecurityEvent;
import com.hotelbooking.auth.entity.SecurityEventType;
import com.hotelbooking.auth.repository.SecurityEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Security audit trail. Written in its own transaction so that failed-login events survive the rollback of the
 * calling operation, and an audit failure never breaks the business operation.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class SecurityAuditService {

    private final SecurityEventRepository repository;

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void log(Long userId, SecurityEventType type, ClientInfo client, String metadata) {
        try {
            SecurityEvent event = new SecurityEvent();
            event.setUserId(userId);
            event.setEventType(type);
            if (client != null) {
                event.setIp(client.ip());
                event.setUserAgent(client.userAgent());
            }
            event.setMetadata(metadata);
            repository.save(event);
        } catch (RuntimeException ex) {
            log.error("Failed to persist security audit event {} for user {}", type, userId, ex);
        }
    }
}
