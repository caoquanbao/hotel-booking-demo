package com.hotelbooking.auth.security;

import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.common.security.JwtSupport;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Auth-service-only check that a user access token was not revoked by a password change / logout-all
 * ({@code tv} claim must equal users.token_version). Other services rely on the short access-token TTL.
 */
public class TokenVersionValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error REVOKED = new OAuth2Error("invalid_token", "Token has been revoked", null);

    private final UserRepository userRepository;

    public TokenVersionValidator(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        if (TokenService.TYPE_SERVICE.equals(jwt.getClaimAsString(JwtSupport.TOKEN_TYPE_CLAIM))) {
            return OAuth2TokenValidatorResult.success();
        }
        Object tv = jwt.getClaim(TokenService.TOKEN_VERSION_CLAIM);
        long userId;
        try {
            userId = Long.parseLong(jwt.getSubject());
        } catch (NumberFormatException ex) {
            return OAuth2TokenValidatorResult.failure(REVOKED);
        }
        if (!(tv instanceof Number tokenVersion)) {
            return OAuth2TokenValidatorResult.failure(REVOKED);
        }
        return userRepository.findTokenVersion(userId)
                .filter(current -> current == tokenVersion.longValue())
                .map(current -> OAuth2TokenValidatorResult.success())
                .orElseGet(() -> OAuth2TokenValidatorResult.failure(REVOKED));
    }
}
