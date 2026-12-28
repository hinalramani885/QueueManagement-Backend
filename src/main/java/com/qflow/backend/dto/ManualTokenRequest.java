package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@Schema(description = "Request for a provider to manually generate a walk-in token for a customer")
public class ManualTokenRequest {

    @NotBlank(message = "Customer name is required")
    @Size(min = 2, max = 100, message = "Name must be between 2 and 100 characters")
    @Schema(description = "Customer full name", example = "Amit Sharma")
    private String name;

    @Pattern(regexp = "^$|^[6-9]\\d{9}$", message = "Phone number must be a valid 10-digit number starting with 6, 7, 8, or 9")
    @Schema(description = "Optional mobile number (10 digits starting with 6-9, for walk-ins with no phone)", example = "9876543210")
    private String phone;

    @Email(message = "Please enter a valid email address")
    @Schema(description = "Optional email address")
    private String email;

    @Size(max = 200, message = "Purpose must be 200 characters or less")
    @Schema(description = "Optional purpose or service note")
    private String purpose;

    @Size(max = 500, message = "Notes must be 500 characters or less")
    @Schema(description = "Optional additional notes")
    private String notes;

    @Schema(description = "Mark as emergency priority (only when queue supports emergency)")
    private Boolean isEmergency = false;
}
