package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Pattern;
import lombok.Data;

@Data
@Schema(description = "User profile update request")
public class UserProfileUpdateRequest {
    @Schema(description = "New name", example = "John Doe")
    private String name;

    @Pattern(regexp = "^[6-9]\\d{9}$", message = "Phone number must be a valid 10-digit number starting with 6, 7, 8, or 9")
    @Schema(description = "New 10-digit mobile number starting with 6, 7, 8, or 9", example = "9876543210")
    private String phoneNumber;

    @Schema(description = "New profile image URL (or upload via separate endpoint)", example = "/uploads/user123.jpg")
    private String profileImageUrl;
}