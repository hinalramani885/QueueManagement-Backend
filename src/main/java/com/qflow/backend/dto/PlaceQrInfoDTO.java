package com.qflow.backend.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.List;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(description = "Public place and queue information loaded when scanning a place QR code")
public class PlaceQrInfoDTO {
    private String placeId;
    private String qrToken;
    private String placeName;
    private String placeType;
    private String address;
    private String description;
    private String providerName;
    private Boolean isActive;
    private String contactPhone;
    private List<QueueSummary> queues;

    @Data
    @Builder
    @NoArgsConstructor
    @AllArgsConstructor
    public static class QueueSummary {
        private String id;
        private String serviceId;
        private String serviceName;
        private Boolean isActive;
        private Integer waitingCount;
        private Integer inServiceCount;
        private Integer estimatedWaitTime;
        private Integer perTokenMinutes;
        private String nowServingToken;
        private Integer maxCapacity;
        private Boolean emergencySupport;
    }
}
