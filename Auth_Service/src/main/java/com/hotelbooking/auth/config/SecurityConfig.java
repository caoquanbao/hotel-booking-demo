package com.hotelbooking.auth.config;

import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.security.JwtKeyProvider;
import com.hotelbooking.auth.security.TokenVersionValidator;
import com.hotelbooking.common.security.JsonSecurityHandlers;
import com.hotelbooking.common.security.JwtSecurityProperties;
import com.hotelbooking.common.security.JwtSupport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;

/**
 * Stateless resource-server configuration of the Auth service. Access tokens are verified with the local public key
 * (no network hop to our own JWKS) plus the token-version check that makes logout-all/password change effective
 * immediately inside Auth.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    static final String[] PUBLIC_POST = {
            "/api/auth/register", "/api/auth/login", "/api/auth/verify-otp", "/api/auth/resend-otp",
            "/api/auth/refresh", "/api/auth/forgot-password", "/api/auth/reset-password",
            "/api/auth/oauth2/token", "/api/auth/oauth2/exchange"
    };
    static final String[] PUBLIC_GET = {
            "/api/auth/verify-email", "/.well-known/jwks.json",
            "/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus",
            "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**"
    };

    /** Catch-all chain (lowest precedence); the optional Google login chain matches only its own paths. */
    @Bean
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.LOWEST_PRECEDENCE)
    public SecurityFilterChain apiSecurity(HttpSecurity http, JsonMapper jsonMapper, JwtDecoder jwtDecoder) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> { })
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, PUBLIC_POST).permitAll()
                        .requestMatchers(HttpMethod.GET, PUBLIC_GET).permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .anyRequest().authenticated())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.decoder(jwtDecoder).jwtAuthenticationConverter(JwtSupport.authenticationConverter()))
                        .authenticationEntryPoint(JsonSecurityHandlers.entryPoint(jsonMapper))
                        .accessDeniedHandler(JsonSecurityHandlers.accessDenied(jsonMapper)))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(JsonSecurityHandlers.entryPoint(jsonMapper))
                        .accessDeniedHandler(JsonSecurityHandlers.accessDenied(jsonMapper)));
        return http.build();
    }

    /** Decoder for tokens this service issued: signature, iss, aud (user audience only), exp, and token version. */
    @Bean
    public JwtDecoder jwtDecoder(JwtKeyProvider keys, AuthProperties properties, UserRepository userRepository) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keys.publicKey()).build();
        JwtSecurityProperties expectations = new JwtSecurityProperties();
        expectations.setIssuer(properties.getJwt().getIssuer());
        expectations.setAudiences(List.of(properties.getJwt().getAudience()));
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtSupport.validator(expectations), new TokenVersionValidator(userRepository)));
        return decoder;
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(12);
    }
}
