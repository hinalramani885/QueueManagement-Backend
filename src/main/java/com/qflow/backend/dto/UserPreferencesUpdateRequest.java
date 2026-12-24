package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;

@Data
@Schema(description = "User preferences update request")
public class UserPreferencesUpdateRequest {
    @Schema(description = "Receive upcoming token email notifications", example = "true")
    private Boolean emailNotifications;

    @Schema(description = "Receive push notifications when configured", example = "true")
    private Boolean pushNotifications;

    @Schema(description = "Preferred UI theme mode", example = "false")
    private Boolean darkMode;
}
