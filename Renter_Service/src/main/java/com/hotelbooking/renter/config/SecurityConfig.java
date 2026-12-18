package com.hotelbooking.renter.config;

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
 * Stateless resource server (JWKS from Auth). Auction and click are public because anonymous visitors see and click
 * ads; both are server-controlled (the auction prices, the click redeems a single-use impression token). Everything
 * that touches money, campaigns, KYC or payouts needs a user token plus an ownership check in the service layer.
 */
@Configuration
@EnableMethodSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain renterSecurity(HttpSecurity http, JsonMapper jsonMapper, JwtDecoder jwtDecoder) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> { })
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/ads/auction/run", "/ads/click").permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/health/**", "/actuator/info", "/actuator/prometheus").permitAll()
                        .requestMatchers(HttpMethod.GET, "/v3/api-docs", "/v3/api-docs/**", "/swagger-ui.html", "/swagger-ui/**").permitAll()
                        .requestMatchers("/error").permitAll()
                        .requestMatchers("/actuator/**").hasRole("ADMIN")
                        .requestMatchers("/api/admin/**").hasRole("ADMIN")
                        .requestMatchers("/ads/analytics/**").hasRole("ADMIN")
                        .requestMatchers("/ads/**").hasAnyRole("OWNER", "ADMIN")
                        .requestMatchers("/renter/verify").hasAnyRole("USER", "OWNER", "ADMIN")
                        .requestMatchers("/renter/**").hasAnyRole("OWNER", "ADMIN")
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
