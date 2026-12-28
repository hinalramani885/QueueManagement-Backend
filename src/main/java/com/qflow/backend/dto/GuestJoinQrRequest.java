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
@Schema(description = "Request for a customer to join a place's queue after scanning its QR code")
public class GuestJoinQrRequest {

    @Schema(description = "Selected queue ID (required for place QR, optional for queue-specific QR)")
    private String queueId;

    @NotBlank(message = "Name is required")
    @Size(min = 2, max = 100, message = "Name must be between 2 and 100 characters")
    @Schema(description = "Customer full name", example = "Rahul Patel")
    private String name;

    @NotBlank(message = "Mobile number is required")
    @Pattern(regexp = "^[6-9]\\d{9}$", message = "Phone number must be a valid 10-digit number starting with 6, 7, 8, or 9")
    @Schema(description = "Customer mobile number (10 digits starting with 6-9)", example = "9876543210")
    private String phone;

    @NotBlank(message = "Email address is required")
    @Email(message = "Please enter a valid email address")
    @Schema(description = "Customer email address", example = "rahul@example.com")
    private String email;

    @Size(max = 200, message = "Purpose must be 200 characters or less")
    @Schema(description = "Optional reason/purpose for visit")
    private String purpose;

    @Size(max = 500, message = "Notes must be 500 characters or less")
    @Schema(description = "Optional additional notes")
    private String notes;
}
