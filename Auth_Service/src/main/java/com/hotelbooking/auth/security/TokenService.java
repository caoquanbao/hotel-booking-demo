package com.hotelbooking.auth.security;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.common.security.JwtSupport;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Issues RS256 access tokens.
 * User token claims: iss, aud=[api audience], sub=userId, email, roles, tv (token version), jti, iat, exp, typ=access.
 * Service token claims: iss, aud=[internal audience], sub=clientId, scope, jti, iat, exp, typ=service.
 */
@Service
public class TokenService {

    public static final String TOKEN_VERSION_CLAIM = "tv";
    public static final String TYPE_ACCESS = "access";
    public static final String TYPE_SERVICE = "service";

    private final JwtEncoder encoder;
    private final JwtKeyProvider keyProvider;
    private final AuthProperties properties;

    public TokenService(JwtKeyProvider keyProvider, AuthProperties properties) {
        this.keyProvider = keyProvider;
        this.properties = properties;
        this.encoder = new NimbusJwtEncoder(new ImmutableJWKSet<>(new JWKSet(keyProvider.signingKey())));
    }

    public IssuedToken issueAccessToken(User user) {
        Instant now = Instant.now();
        Instant expiresAt = now.plus(properties.getJwt().getAccessTokenTtl());
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.getJwt().getIssuer())
                .audience(List.of(properties.getJwt().getAudience()))
                .subject(String.valueOf(user.getId()))
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(expiresAt)
                .id(UUID.randomUUID().toString())
                .claim(JwtSupport.EMAIL_CLAIM, user.getEmail())
                .claim(JwtSupport.ROLES_CLAIM, List.of(user.getRole().name()))
                .claim(TOKEN_VERSION_CLAIM, user.getTokenVersion())
                .claim(JwtSupport.TOKEN_TYPE_CLAIM, TYPE_ACCESS)
                .build();
        return new IssuedToken(encode(claims), properties.getJwt().getAccessTokenTtl().toSeconds());
    }

    public IssuedToken issueServiceToken(String clientId, List<String> scopes) {
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.getJwt().getIssuer())
                .audience(List.of(properties.getJwt().getInternalAudience()))
                .subject(clientId)
                .issuedAt(now)
                .notBefore(now)
                .expiresAt(now.plus(properties.getJwt().getServiceTokenTtl()))
                .id(UUID.randomUUID().toString())
                .claim(JwtSupport.SCOPE_CLAIM, String.join(" ", scopes))
                .claim(JwtSupport.TOKEN_TYPE_CLAIM, TYPE_SERVICE)
                .build();
        return new IssuedToken(encode(claims), properties.getJwt().getServiceTokenTtl().toSeconds());
    }

    private String encode(JwtClaimsSet claims) {
        JwsHeader header = JwsHeader.with(SignatureAlgorithm.RS256).keyId(keyProvider.signingKey().getKeyID()).build();
        return encoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
    }

    public record IssuedToken(String value, long expiresInSeconds) {
    }
}
