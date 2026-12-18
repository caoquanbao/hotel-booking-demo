package com.hotelbooking.auth.service;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.security.TokenService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

/** OAuth2 client-credentials grant for service-to-service calls (clients configured from secrets/env). */
@Service
@RequiredArgsConstructor
public class ServiceClientService {

    private final AuthProperties properties;
    private final TokenService tokenService;

    public IssuedServiceToken issue(String clientId, String clientSecret) {
        AuthProperties.ServiceClient client = properties.getServiceClients().stream()
                .filter(c -> c.getClientId().equals(clientId))
                .findFirst()
                .orElse(null);
        // constant-time compare even when the client id is unknown
        String expected = client == null ? "x".repeat(32) : client.getClientSecret();
        boolean ok = MessageDigest.isEqual(expected.getBytes(StandardCharsets.UTF_8),
                clientSecret == null ? new byte[0] : clientSecret.getBytes(StandardCharsets.UTF_8));
        if (client == null || !ok) {
            throw AuthErrors.invalidClient();
        }
        return new IssuedServiceToken(tokenService.issueServiceToken(client.getClientId(), client.getScopes()), client.getScopes());
    }

    public record IssuedServiceToken(TokenService.IssuedToken token, java.util.List<String> scopes) {
    }
}
