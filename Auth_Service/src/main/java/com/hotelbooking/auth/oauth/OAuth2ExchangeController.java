package com.hotelbooking.auth.oauth;

import com.hotelbooking.auth.dto.AuthResponse;
import com.hotelbooking.auth.service.ClientInfo;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Auth")
@RestController
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "auth.google", name = "enabled", havingValue = "true")
public class OAuth2ExchangeController {

    public record ExchangeRequest(@NotBlank @Size(max = 128) String code) {
    }

    private final GoogleLoginService googleLogin;

    @Operation(summary = "Exchange the one-time code from the Google login redirect for tokens")
    @PostMapping("/api/auth/oauth2/exchange")
    public AuthResponse exchange(@Valid @RequestBody ExchangeRequest request, HttpServletRequest http) {
        return googleLogin.exchange(request.code(), ClientInfo.from(http));
    }
}
