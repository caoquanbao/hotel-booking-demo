package com.hotelbooking.auth.web;

import com.hotelbooking.auth.security.JwtKeyProvider;
import com.hotelbooking.auth.service.AuthErrors;
import com.hotelbooking.auth.service.ServiceClientService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

@Tag(name = "Token endpoints")
@RestController
@RequiredArgsConstructor
public class TokenEndpointController {

    private final JwtKeyProvider keyProvider;
    private final ServiceClientService serviceClientService;

    @Operation(summary = "Public signing keys (JWKS) used by the gateway and resource servers")
    @GetMapping(value = "/.well-known/jwks.json", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Map<String, Object>> jwks() {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.maxAge(Duration.ofMinutes(5)))
                .body(keyProvider.publicJwkSet().toJSONObject());
    }

    @Operation(summary = "OAuth2 client-credentials grant for internal service clients (HTTP Basic client auth)")
    @PostMapping(value = "/api/auth/oauth2/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    public Map<String, Object> token(@RequestParam("grant_type") String grantType,
                                     @RequestHeader(value = "Authorization", required = false) String authorization) {
        if (!"client_credentials".equals(grantType)) {
            throw new com.hotelbooking.common.web.ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                    "UNSUPPORTED_GRANT_TYPE", "Only client_credentials is supported");
        }
        if (authorization == null || !authorization.startsWith("Basic ")) {
            throw AuthErrors.invalidClient();
        }
        String decoded;
        try {
            decoded = new String(Base64.getDecoder().decode(authorization.substring(6).trim()), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException ex) {
            throw AuthErrors.invalidClient();
        }
        int sep = decoded.indexOf(':');
        if (sep <= 0) {
            throw AuthErrors.invalidClient();
        }
        var issued = serviceClientService.issue(decoded.substring(0, sep), decoded.substring(sep + 1));
        return Map.of(
                "access_token", issued.token().value(),
                "token_type", "Bearer",
                "expires_in", issued.token().expiresInSeconds(),
                "scope", String.join(" ", issued.scopes()));
    }
}
