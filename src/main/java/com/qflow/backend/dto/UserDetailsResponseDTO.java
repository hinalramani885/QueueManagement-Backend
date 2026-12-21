package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import java.util.Map;

@Data
@Schema(description = "User details for a token (privacy‑aware)")
public class UserDetailsResponseDTO {
    @Schema(description = "User ID", example = "67b1a2c3d4e5f67890123460")
    private String userId;

    @Schema(description = "User's name", example = "John Doe")
    private String userName;

    @Schema(description = "Purpose of joining (e.g., consultation)", example = "Fever")
    private String purpose;

    @Schema(description = "Medical condition or special notes", example = "High fever")
    private String condition;

    @Schema(description = "Additional notes", example = "Bring ID card")
    private String notes;

    @Schema(description = "Custom fields (key‑value pairs)")
    private Map<String, String> customFields;

    @Schema(description = "Whether details are visible to the current requester", example = "true")
    private Boolean detailsVisible;

    @Schema(description = "Customer mobile number (for QR guest / walk-in tokens or registered users)")
    private String phone;

    @Schema(description = "Customer email address (for QR guest / walk-in tokens or registered users)")
    private String email;

    @Schema(description = "Whether this token belongs to a guest/walk-in customer")
    private Boolean isGuest;

    @Schema(description = "How this token was created: APP, QR_GUEST, or MANUAL")
    private String entrySource;

    @Schema(description = "When the token was issued")
    private java.time.LocalDateTime issuedAt;

    @Schema(description = "Current token status")
    private String status;
}