package com.hotelbooking.gateway;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

@ConfigurationProperties(prefix = "gateway")
public class GatewayProperties {

    /** Browser origins allowed by CORS (the frontend). */
    private List<String> corsAllowedOrigins = List.of("http://localhost:3000");
    private Jwt jwt = new Jwt();

    public List<String> getCorsAllowedOrigins() { return corsAllowedOrigins; }
    public void setCorsAllowedOrigins(List<String> corsAllowedOrigins) { this.corsAllowedOrigins = corsAllowedOrigins; }
    public Jwt getJwt() { return jwt; }
    public void setJwt(Jwt jwt) { this.jwt = jwt; }

    public static class Jwt {
        private String jwkSetUri = "http://localhost:8080/.well-known/jwks.json";
        private String issuer = "hotel-booking-auth";
        /** User tokens and partner service tokens (client credentials) are both accepted at the edge. */
        private List<String> audiences = List.of("hotel-booking-api", "hotel-booking-internal");

        public String getJwkSetUri() { return jwkSetUri; }
        public void setJwkSetUri(String jwkSetUri) { this.jwkSetUri = jwkSetUri; }
        public String getIssuer() { return issuer; }
        public void setIssuer(String issuer) { this.issuer = issuer; }
        public List<String> getAudiences() { return audiences; }
        public void setAudiences(List<String> audiences) { this.audiences = audiences; }
    }
}
