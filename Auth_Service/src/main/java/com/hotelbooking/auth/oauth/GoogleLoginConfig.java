package com.hotelbooking.auth.oauth;

import com.hotelbooking.auth.config.AuthProperties;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.service.ClientInfo;
import com.hotelbooking.common.web.ApiException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.core.user.OAuth2User;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.AuthenticationFailureHandler;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * Optional Google sign-in ({@code auth.google.enabled=true} plus the {@code spring.security.oauth2.client.registration.google.*}
 * settings, see the {@code google} profile). Only this chain uses an HTTP session, and only for the OAuth2 state
 * round-trip; the session is invalidated after the redirect.
 */
@Slf4j
@Configuration
@ConditionalOnProperty(prefix = "auth.google", name = "enabled", havingValue = "true")
public class GoogleLoginConfig {

    @Bean
    @Order(1)
    public SecurityFilterChain googleLoginChain(HttpSecurity http, GoogleLoginService googleLogin, AuthProperties properties) throws Exception {
        String callback = properties.getLinks().getFrontendBaseUrl() + "/oauth2/callback";
        AuthenticationSuccessHandler success = (request, response, authentication) -> {
            OAuth2User principal = (OAuth2User) authentication.getPrincipal();
            String target;
            try {
                User user = googleLogin.findOrCreate(principal.getAttribute("email"),
                        Boolean.TRUE.equals(principal.getAttribute("email_verified")), ClientInfo.from(request));
                String code = googleLogin.issueExchangeCode(user.getId());
                target = UriComponentsBuilder.fromUriString(callback).fragment("code=" + code).build().toUriString();
            } catch (ApiException ex) {
                target = UriComponentsBuilder.fromUriString(callback).fragment("error=" + ex.getCode()).build().toUriString();
            }
            if (request.getSession(false) != null) {
                request.getSession(false).invalidate();
            }
            response.sendRedirect(target);
        };
        AuthenticationFailureHandler failure = (request, response, ex) -> {
            log.info("Google login failed: {}", ex.getClass().getSimpleName());
            response.sendRedirect(UriComponentsBuilder.fromUriString(callback).fragment("error=OAUTH2_FAILED").build().toUriString());
        };
        http.securityMatcher("/oauth2/**", "/login/oauth2/**")
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED))
                .authorizeHttpRequests(a -> a.anyRequest().permitAll())
                .oauth2Login(o -> o.successHandler(success).failureHandler(failure));
        return http.build();
    }
}
