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

    @NotBlank(message = "Queue ID is required")
    @Schema(description = "Selected queue ID at the scanned place")
    private String queueId;

    @NotBlank(message = "Name is required")
    @Size(min = 2, max = 100, message = "Name must be between 2 and 100 characters")
    @Schema(description = "Customer full name", example = "Rahul Patel")
    private String name;

    @NotBlank(message = "Mobile number is required")
    @Pattern(regexp = "^[0-9+\\-\\s()]{7,20}$", message = "Please enter a valid mobile number")
    @Schema(description = "Customer mobile number", example = "9876543210")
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
