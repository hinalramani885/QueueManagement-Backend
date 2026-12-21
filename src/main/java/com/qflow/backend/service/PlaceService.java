package com.qflow.backend.service;

import com.qflow.backend.dto.PlaceDTO;
import com.qflow.backend.model.Place;
import com.qflow.backend.repository.PlaceRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.bson.types.ObjectId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.mongodb.core.geo.GeoJsonPoint;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.*;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class PlaceService {

    private static final Pattern MOBILE_NUMBER = Pattern.compile("^[6-9]\\d{9}$");

    private final PlaceRepository placeRepository;
    private final AuditLogService auditLogService;
    private final QRCodeService qrCodeService;

    @Value("${app.frontend-url:https://localhost:5173}")
    private String frontendUrl = "https://localhost:5173";

    public String buildJoinUrl(String qrToken) {
        String base = (frontendUrl == null || frontendUrl.isBlank()) ? "https://localhost:5173" : frontendUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/join/" + qrToken;
    }

    public String buildQueueJoinUrl(String qrToken) {
        String base = (frontendUrl == null || frontendUrl.isBlank()) ? "https://localhost:5173" : frontendUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/join/queue/" + qrToken;
    }

    private String generateUniqueToken() {
        if (qrCodeService == null) {
            return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        for (int i = 0; i < 5; i++) {
            String candidate = qrCodeService.generateUniqueQrToken();
            if (placeRepository.findByQrToken(candidate).isEmpty()) {
                return candidate;
            }
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    private void assignNewQrCode(Place place) {
        String token = generateUniqueToken();
        place.setQrToken(token);
        place.setQrGeneratedAt(LocalDateTime.now());
        if (qrCodeService != null) {
            String joinUrl = buildJoinUrl(token);
            place.setQrCodeBase64(qrCodeService.generateQRCodeBase64(joinUrl, 400, 400));
        }
    }

    /** Ensures legacy places created before automatic QR generation receive a unique QR code. */
    @CacheEvict(value = {"places", "placesByAdmin"}, allEntries = true)
    public Place ensurePlaceQrCode(Place place) {
        if (place.getQrToken() != null && !place.getQrToken().isBlank()
                && place.getQrCodeBase64() != null && !place.getQrCodeBase64().isBlank()) {
            return place;
        }
        if (place.getQrToken() == null || place.getQrToken().isBlank()) {
            place.setQrToken(generateUniqueToken());
        }
        if (qrCodeService != null) {
            place.setQrCodeBase64(qrCodeService.generateQRCodeBase64(buildJoinUrl(place.getQrToken()), 400, 400));
        }
        place.setQrGeneratedAt(LocalDateTime.now());
        return placeRepository.save(place);
    }

    @CacheEvict(value = {"places", "placesByAdmin"}, allEntries = true)
    public Place regeneratePlaceQrCode(String placeId) {
        Place place = getPlaceById(placeId);
        assignNewQrCode(place);
        Place saved = placeRepository.save(place);
        Map<String, Object> details = new HashMap<>();
        details.put("placeId", saved.getId());
        details.put("adminId", saved.getAdminId());
        auditLogService.logEvent("PLACE_QR_REGENERATED", "QR code regenerated for place: " + saved.getName(), details);
        return saved;
    }

    public Place getPlaceByQrToken(String qrToken) {
        return placeRepository.findByQrToken(qrToken)
                .orElseThrow(() -> new com.qflow.backend.exception.ResourceNotFoundException("Place not found for this QR code"));
    }

    @CacheEvict(value = {"places", "placesByAdmin", "services", "servicesByPlace", "queues", "queuesByPlace"}, allEntries = true)
    public Place createPlace(PlaceDTO placeDTO) {
        // Admin flow (unchanged): the admin in the DTO is the creator
        return createPlace(placeDTO, placeDTO.getAdminId(), "ADMIN");
    }

    /**
     * Creates a place. {@code placeDTO.adminId} is the owning admin (for a provider: the provider's admin), and
     * {@code creatorId}/{@code creatorRole} record who created it. Clears place, service and queue caches.
     */
    @CacheEvict(value = {"places", "placesByAdmin", "services", "servicesByPlace", "queues", "queuesByPlace"}, allEntries = true)
    public Place createPlace(PlaceDTO placeDTO, String creatorId, String creatorRole) {
        log.debug("Creating new place: {} by {} ({})", placeDTO, creatorId, creatorRole);
        validateContactPhone(placeDTO.getContactInfo());

        Place place = new Place();
        place.setName(placeDTO.getName());
        place.setType(placeDTO.getType());
        place.setAddress(placeDTO.getAddress());

        if (placeDTO.getLocation() != null && placeDTO.getLocation().length == 2) {
            double lon = placeDTO.getLocation()[0];
            double lat = placeDTO.getLocation()[1];
            GeoJsonPoint geoPoint = new GeoJsonPoint(lon, lat);
            log.debug("Converted DTO location {} to GeoJsonPoint {}", placeDTO.getLocation(), geoPoint);
            place.setLocation(geoPoint);
        } else {
            log.warn("PlaceDTO location is null or invalid: {}", placeDTO.getLocation());
        }

        place.setAdminId(placeDTO.getAdminId());
        place.setImageUrls(placeDTO.getImageUrls());
        place.setDescription(placeDTO.getDescription());
        place.setRating(placeDTO.getRating() != null ? placeDTO.getRating() : 0.0);
        place.setTotalRatings(placeDTO.getTotalRatings() != null ? placeDTO.getTotalRatings() : 0);
        place.setContactInfo(placeDTO.getContactInfo());
        place.setBusinessHours(placeDTO.getBusinessHours());
        place.setIsActive(placeDTO.getIsActive() != null ? placeDTO.getIsActive() : true);
        place.setCreatedBy(creatorId);
        place.setCreatedByRole(creatorRole);
        assignNewQrCode(place);

        Place savedPlace = placeRepository.save(place); // save first

        Map<String, Object> details = new HashMap<>();
        details.put("placeId", savedPlace.getId());
        details.put("adminId", placeDTO.getAdminId());
        details.put("createdBy", creatorId);
        details.put("createdByRole", creatorRole);
        auditLogService.logEvent("PLACE_CREATED",
                "Place created: " + placeDTO.getName(),
                details);

        return savedPlace;
    }

    @Cacheable(value = "places", key = "#id")
    public Place getPlaceById(String id) {
        log.debug("Fetching place with ID: {}", id);
        return placeRepository.findById(id)
                .orElseThrow(() -> {
                    log.error("Place not found with ID: {}", id);
                    return new RuntimeException("Place not found with id: " + id);
                });
    }

    @Cacheable(value = "placesByAdmin", key = "#adminId", condition = "#adminId != null")
    public List<Place> getPlacesByAdminId(String adminId) {
        if (adminId == null || adminId.isBlank()) {
            // Independent providers have no admin; never match places that merely lack an adminId
            return List.of();
        }
        log.debug("Fetching places by admin ID: {}", adminId);
        List<Place> places = placeRepository.findByAdminId(adminId);
        log.info("Found {} places for admin {}", places.size(), adminId);
        return places;
    }

    public boolean isPlaceOwnedByAdmin(String placeId, String adminId) {
        Optional<Place> place = placeRepository.findById(placeId);
        return place.isPresent() && adminId != null && adminId.equals(place.get().getAdminId());
    }

    public List<Place> getPlacesByType(String type) {
        log.debug("Fetching places by type: {}", type);
        List<Place> places = placeRepository.findByType(type);
        log.info("Found {} places of type {}", places.size(), type);
        return places;
    }

    public List<Place> getNearbyPlaces(double longitude, double latitude, double radius) {
        log.debug("Searching nearby places [lon={}, lat={}, radius={}km]", longitude, latitude, radius);
        double maxDistance = radius * 1000;
        List<Place> places = placeRepository.findByLocationNear(longitude, latitude, maxDistance);
        log.info("Found {} nearby places", places.size());
        return places;
    }

    @CacheEvict(value = {"places", "placesByAdmin", "services", "servicesByPlace", "queues", "queuesByPlace"}, allEntries = true)
    public Place updatePlace(String id, PlaceDTO placeDTO) {
        log.info("Updating place with ID: {}", id);
        Place place = getPlaceById(id);

        if (placeDTO.getName() != null) place.setName(placeDTO.getName());
        if (placeDTO.getType() != null) place.setType(placeDTO.getType());
        if (placeDTO.getAddress() != null) place.setAddress(placeDTO.getAddress());
        if (placeDTO.getLocation() != null && placeDTO.getLocation().length == 2) {
            place.setLocation(new GeoJsonPoint(placeDTO.getLocation()[0], placeDTO.getLocation()[1]));
        }
        if (placeDTO.getImageUrls() != null) place.setImageUrls(placeDTO.getImageUrls());
        if (placeDTO.getDescription() != null) place.setDescription(placeDTO.getDescription());
        if (placeDTO.getRating() != null) place.setRating(placeDTO.getRating());
        if (placeDTO.getTotalRatings() != null) place.setTotalRatings(placeDTO.getTotalRatings());
        if (placeDTO.getContactInfo() != null) {
            validateContactPhone(placeDTO.getContactInfo());
            place.setContactInfo(placeDTO.getContactInfo());
        }
        if (placeDTO.getBusinessHours() != null) place.setBusinessHours(placeDTO.getBusinessHours());
        if (placeDTO.getIsActive() != null) place.setIsActive(placeDTO.getIsActive());

        Place updated = placeRepository.save(place);
        log.info("Place updated successfully with ID: {}", id);

        Map<String, Object> details = new HashMap<>();
        details.put("placeId", id);
        details.put("adminId", updated.getAdminId());
        auditLogService.logEvent("PLACE_UPDATED", "Place updated: " + updated.getName(), details);
        return updated;
    }

    @CacheEvict(value = {"places", "placesByAdmin", "services", "servicesByPlace", "queues", "queuesByPlace"}, allEntries = true)
    public void deletePlace(String id) {
        log.warn("Deleting place with ID: {}", id);
        Place place = getPlaceById(id);
        placeRepository.delete(place);
        log.info("Place deleted successfully with ID: {}", id);

        Map<String, Object> details = new HashMap<>();
        details.put("placeId", id);
        details.put("adminId", place.getAdminId());
        auditLogService.logEvent("PLACE_DELETED", "Place deleted: " + place.getName(), details);
    }

    public List<Place> getAllPlaces() {
        log.debug("Fetching all places");
        List<Place> places = placeRepository.findAll();
        log.info("Found {} places", places.size());
        return places;
    }


        public List<Place> getPlacesByIds(List<String> placeIds) {
            if (placeIds == null || placeIds.isEmpty()) {
                return new ArrayList<>();
            }
            // This method will now convert the String IDs to ObjectId before querying
            List<ObjectId> objectIds = placeIds.stream()
                    .map(ObjectId::new)
                    .collect(Collectors.toList());
            return placeRepository.findFavoritesByIdIn(objectIds);
        }


    public Page<Place> getAllPlacesPaginated(Pageable pageable) {
        log.debug("Fetching paginated places with pageable: {}", pageable);
        return placeRepository.findAll(pageable);
    }

    public List<Place> getTopRatedPlaces(int limit) {
        return placeRepository.findTopByOrderByRatingDesc(PageRequest.of(0, limit));
    }

    private static void validateContactPhone(Map<String, String> contactInfo) {
        if (contactInfo == null) return;
        String phone = contactInfo.get("phone");
        if (phone == null || phone.isBlank()) return;
        String trimmed = phone.trim();
        if (!MOBILE_NUMBER.matcher(trimmed).matches()) {
            throw new IllegalArgumentException("Phone number must be a valid 10-digit number starting with 6, 7, 8, or 9");
        }
        contactInfo.put("phone", trimmed);
    }
    
}