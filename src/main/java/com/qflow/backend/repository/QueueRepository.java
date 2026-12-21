package com.qflow.backend.repository;

import com.qflow.backend.model.Queue;
import org.springframework.data.mongodb.repository.MongoRepository;
import java.util.List;
import java.util.Optional;

public interface QueueRepository extends MongoRepository<Queue, String> {
    Optional<Queue> findByQrToken(String qrToken);
    List<Queue> findByProviderId(String providerId);
    List<Queue> findByPlaceId(String placeId);
    List<Queue> findByServiceId(String serviceId);
    List<Queue> findByIsActive(boolean isActive);
    List<Queue> findByPlaceIdIn(List<String> placeIds);
}