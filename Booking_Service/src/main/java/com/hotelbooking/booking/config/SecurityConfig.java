package com.hotelbooking.booking.config;

import com.hotelbooking.common.security.JsonSecurityHandlers;
import com.hotelbooking.common.security.JwtSupport;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import tools.jackson.databind.json.JsonMapper;

/**
 * Stateless resource server. Access tokens are verified against the Auth service JWKS (signature, iss, aud, exp);
 * customer endpoints need a user token (audience hotel-booking-api), payment IPNs are public and verified by signature.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain bookingSecurity(HttpSecurity http, JsonMapper jsonMapper, JwtDecoder jwtDecoder) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> { })
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/api/customer/hotels/search").permitAll()
                        .requestMatchers("/api/payments/**").permitAll()
                        .requestMatchers("/api/mock-payments/**").permitAll() // bean exists only in dev/test with payment.mode=MOCK
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers("/api/customer/**").hasAnyRole("USER", "OWNER", "ADMIN")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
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
}
