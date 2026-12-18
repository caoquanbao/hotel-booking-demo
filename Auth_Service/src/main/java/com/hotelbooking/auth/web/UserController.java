package com.hotelbooking.auth.web;

import com.hotelbooking.auth.dto.AuthDtos.ChangePasswordRequest;
import com.hotelbooking.auth.dto.AuthDtos.MessageResponse;
import com.hotelbooking.auth.dto.AuthDtos.UserProfile;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.service.AccountService;
import com.hotelbooking.auth.service.AuthErrors;
import com.hotelbooking.auth.service.ClientInfo;
import com.hotelbooking.common.security.CurrentUser;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Tag(name = "Users")
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserRepository userRepository;
    private final AccountService accountService;

    @GetMapping("/me")
    public UserProfile me() {
        return userRepository.findById(CurrentUser.id())
                .map(u -> new UserProfile(u.getId(), u.getEmail(), u.getRole().name(), u.getProvider().name(), u.isEmailVerified()))
                .orElseThrow(AuthErrors::invalidCredentials);
    }

    @PostMapping("/change-password")
    public MessageResponse changePassword(@Valid @RequestBody ChangePasswordRequest request, HttpServletRequest http) {
        accountService.changePassword(CurrentUser.id(), request.oldPassword(), request.newPassword(), ClientInfo.from(http));
        return new MessageResponse("PASSWORD_CHANGED");
    }
}
