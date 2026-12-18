package com.hotelbooking.common.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings every resource server uses to validate access tokens issued by the Auth service. */
@ConfigurationProperties(prefix = "platform.security.jwt")
public class JwtSecurityProperties {

    /** JWKS endpoint of the Auth service, e.g. http://auth-service:8080/.well-known/jwks.json */
    private String jwkSetUri;
    /** Expected {@code iss} claim. */
    private String issuer = "hotel-booking-auth";
    /** Audience this service accepts (user tokens use hotel-booking-api; service tokens hotel-booking-internal). */
    private java.util.List<String> audiences = java.util.List.of("hotel-booking-api");

    public String getJwkSetUri() { return jwkSetUri; }
    public void setJwkSetUri(String jwkSetUri) { this.jwkSetUri = jwkSetUri; }
    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public java.util.List<String> getAudiences() { return audiences; }
    public void setAudiences(java.util.List<String> audiences) { this.audiences = audiences; }
}
