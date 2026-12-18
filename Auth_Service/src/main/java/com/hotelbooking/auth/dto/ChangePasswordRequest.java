package com.hotelbooking.auth.dto;

import lombok.*;

@Getter @Setter
@NoArgsConstructor @AllArgsConstructor
public class ChangePasswordRequest {
    private String oldPassword;
    private String newPassword;
}