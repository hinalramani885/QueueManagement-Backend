package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Public token ticket status returned to a QR guest customer")
public class GuestTokenResponse {
    private String tokenId;
    private String shortTokenId;
    private String queueId;
    private String queueName;
    private String placeId;
    private String placeName;
    private String providerName;
    private String customerName;
    private String status;
    private Integer position;
    private Integer peopleAhead;
    private Integer waitingCount;
    private Integer estimatedWaitTime;
    private String nowServingToken;
    private String entrySource;
    private LocalDateTime issuedAt;
    private LocalDateTime servedAt;
    private LocalDateTime completedAt;
    private String cancellationReason;
    private String ticketCode;
}
