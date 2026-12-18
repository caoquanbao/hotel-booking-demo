package com.hotelbooking.auth.controller;

import com.hotelbooking.auth.dto.ChangePasswordRequest;
import com.hotelbooking.auth.entity.User;
import com.hotelbooking.auth.exception.ResourceNotFoundException;
import com.hotelbooking.auth.repository.UserRepository;
import com.hotelbooking.auth.service.AccountSecurityService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserRepository userRepository;
    private final AccountSecurityService accountSecurityService;

    @PostMapping("/change-password")
    public void changePassword(Authentication authentication,
                               @RequestBody ChangePasswordRequest req) {

        String email = authentication.getName(); // nếu mày set principal = email
        User user = userRepository.findByEmail(email)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy người dùng"));

        accountSecurityService.changePassword(user, req);
    }
}
