package com.qflow.backend.service;

import com.qflow.backend.dto.PasswordChangeRequest;
import com.qflow.backend.dto.UserPreferencesUpdateRequest;
import com.qflow.backend.dto.UserProfileUpdateRequest;
import com.qflow.backend.dto.UserTokenHistoryDTO;
import com.qflow.backend.enums.TokenStatus;
import com.qflow.backend.exception.ResourceNotFoundException;
import com.qflow.backend.model.*;
import com.qflow.backend.model.Queue;
import com.qflow.backend.repository.FeedbackRepository;
import com.qflow.backend.repository.QueueRepository;
import com.qflow.backend.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.aggregation.AggregationResults;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final QueueRepository queueRepository;
    private final FeedbackRepository feedbackRepository;
    private final PlaceService placeService;
    private final MongoTemplate mongoTemplate;

    public void updateUserProfile(String userId, UserProfileUpdateRequest request) {
        log.info("Attempting to update user profile for user ID: {}", userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            if (request.getName() != null && !request.getName().isBlank()) {
                user.setName(request.getName());
                log.debug("Updating name for user {}: {}", userId, request.getName());
            }
            if (request.getPhoneNumber() != null && !request.getPhoneNumber().isBlank()) {
                user.setPhoneNumber(request.getPhoneNumber());
                log.debug("Updating phone number for user {}: {}", userId, request.getPhoneNumber());
            }
            if (request.getProfileImageUrl() != null) {
                user.setProfileImageUrl(request.getProfileImageUrl());
                log.debug("Updating profile image URL for user {}: {}", userId, request.getProfileImageUrl());
            }

            userRepository.save(user);
            log.info("User profile successfully updated for user ID: {}", userId);
        } catch (Exception e) {
            log.error("Failed to update user profile for user ID: {}. Error: {}", userId, e.getMessage());
            throw e;
        }
    }

    public User.UserPreferences updateUserPreferences(String userId, UserPreferencesUpdateRequest request) {
        log.info("Updating preferences for user ID: {}", userId);
        User user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        User.UserPreferences prefs = user.getPreferences();
        if (prefs == null) {
            prefs = User.UserPreferences.builder()
                    .emailNotifications(true)
                    .pushNotifications(true)
                    .darkMode(false)
                    .favoritePlaceIds(new ArrayList<>())
                    .build();
        }
        if (request.getEmailNotifications() != null) {
            prefs.setEmailNotifications(request.getEmailNotifications());
        }
        if (request.getPushNotifications() != null) {
            prefs.setPushNotifications(request.getPushNotifications());
        }
        if (request.getDarkMode() != null) {
            prefs.setDarkMode(request.getDarkMode());
        }

        user.setPreferences(prefs);
        userRepository.save(user);
        log.info("Preferences successfully updated for user ID: {}", userId);
        return prefs;
    }

    public void changePassword(String userId, PasswordChangeRequest request) {
        log.info("Attempting to change password for user ID: {}", userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            if (!passwordEncoder.matches(request.getCurrentPassword(), user.getPassword())) {
                log.warn("Password change failed for user {}: Incorrect current password.", userId);
                throw new RuntimeException("Incorrect current password");
            }

            user.setPassword(passwordEncoder.encode(request.getNewPassword()));
            userRepository.save(user);
            log.info("Password successfully changed for user ID: {}", userId);
        } catch (Exception e) {
            log.error("Failed to change password for user ID: {}. Error: {}", userId, e.getMessage());
            throw e;
        }
    }

    public void deleteAccount(String userId) {
        log.info("Attempting to delete account for user ID: {}", userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            userRepository.delete(user);
            log.info("Account for user ID: {} has been successfully deleted.", userId);
        } catch (Exception e) {
            log.error("Failed to delete account for user ID: {}. Error: {}", userId, e.getMessage());
            throw e;
        }
    }

    public List<String> getFavoritePlaces(String userId) {
        log.info("Fetching favorite places for user ID: {}", userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            List<String> favorites = (user.getPreferences() != null && user.getPreferences().getFavoritePlaceIds() != null)
                    ? user.getPreferences().getFavoritePlaceIds()
                    : new ArrayList<>();
            log.info("Successfully fetched {} favorite places for user ID: {}", favorites.size(), userId);
            log.info("favourite {}" ,favorites);
            return favorites;
        } catch (Exception e) {
            log.error("Failed to fetch favorite places for user ID: {}. Error: {}", userId, e.getMessage());
            throw e;
        }
    }

    public void addFavoritePlace(String userId, String placeId) {
        log.info("Attempting to add favorite place {} for user ID: {}", placeId, userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            if (user.getPreferences() == null) {
                user.setPreferences(User.UserPreferences.builder()
                        .favoritePlaceIds(new ArrayList<>())
                        .build());
                log.debug("Initializing preferences for user {}", userId);
            }

            if (user.getPreferences().getFavoritePlaceIds() == null) {
                user.getPreferences().setFavoritePlaceIds(new ArrayList<>());
                log.debug("Initializing favorite place IDs list for user {}", userId);
            }

            if (!user.getPreferences().getFavoritePlaceIds().contains(placeId)) {
                user.getPreferences().getFavoritePlaceIds().add(placeId);
                userRepository.save(user);
                log.info("Successfully added place {} to favorites for user {}", placeId, userId);
            } else {
                log.info("Place {} is already a favorite for user {}. No action taken.", placeId, userId);
            }
        } catch (Exception e) {
            log.error("Failed to add favorite place {} for user {}. Error: {}", placeId, userId, e.getMessage());
            throw e;
        }
    }

    public void removeFavoritePlace(String userId, String placeId) {
        log.info("Attempting to remove favorite place {} for user ID: {}", placeId, userId);
        try {
            User user = userRepository.findById(userId)
                    .orElseThrow(() -> new RuntimeException("User not found"));

            if (user.getPreferences() != null && user.getPreferences().getFavoritePlaceIds() != null) {
                boolean removed = user.getPreferences().getFavoritePlaceIds().remove(placeId);
                if (removed) {
                    userRepository.save(user);
                    log.info("Successfully removed place {} from favorites for user {}", placeId, userId);
                } else {
                    log.warn("Place {} was not found in favorites for user {}. No action taken.", placeId, userId);
                }
            } else {
                log.warn("User {} has no favorite places to remove from.", userId);
            }
        } catch (Exception e) {
            log.error("Failed to remove favorite place {} for user {}. Error: {}", placeId, userId, e.getMessage());
            throw e;
        }
    }

    private String normalizeDigitsForMatch(String phone) {
        if (phone == null || phone.isBlank()) {
            return null;
        }
        String digits = phone.replaceAll("[^0-9]", "");
        if (digits.isEmpty()) {
            return null;
        }
        return digits.length() > 10 ? digits.substring(digits.length() - 10) : digits;
    }

    private boolean isTokenOwnedByUser(QueueToken token, String userId, String normalizedEmail, String normalizedPhone) {
        if (token == null) {
            return false;
        }
        if (userId != null && userId.equals(token.getUserId())) {
            return true;
        }
        if (normalizedEmail != null && token.getGuestEmail() != null
                && normalizedEmail.equalsIgnoreCase(token.getGuestEmail().trim())) {
            return true;
        }
        if (normalizedPhone != null && token.getGuestPhone() != null) {
            String tokenPhone = normalizeDigitsForMatch(token.getGuestPhone());
            return normalizedPhone.equals(tokenPhone);
        }
        return false;
    }

    public Map<String, Object> getUserTokenHistory(String userId, int days) {
        log.info("Fetching token usage history for last {} days for user: {}", days, userId);
        int safeDays = Math.max(days, 1);
        LocalDate startDate = LocalDate.now().minusDays(safeDays - 1);
        LocalDateTime start = startDate.atStartOfDay();

        User user = userRepository.findById(userId).orElse(null);
        String normalizedEmail = (user != null && user.getEmail() != null && !user.getEmail().isBlank())
                ? user.getEmail().trim().toLowerCase() : null;
        String normalizedPhone = (user != null) ? normalizeDigitsForMatch(user.getPhoneNumber()) : null;

        List<Queue> allQueues = queueRepository.findAll();

        Map<LocalDate, Long> dailyCounts = new HashMap<>();
        long totalTokens = 0;
        long completedTokens = 0;

        for (Queue q : allQueues) {
            if (q.getTokens() == null) continue;
            for (QueueToken t : q.getTokens()) {
                if (!isTokenOwnedByUser(t, userId, normalizedEmail, normalizedPhone)) continue;
                LocalDateTime eventTime = t.getIssuedAt() != null ? t.getIssuedAt() : t.getCompletedAt();
                if (eventTime == null || eventTime.isBefore(start)) continue;

                LocalDate day = eventTime.toLocalDate();
                dailyCounts.merge(day, 1L, Long::sum);
                totalTokens++;
                if (TokenStatus.COMPLETED.toString().equals(t.getStatus())) {
                    completedTokens++;
                }
            }
        }

        List<String> dates = new ArrayList<>();
        List<Long> counts = new ArrayList<>();
        for (int i = safeDays - 1; i >= 0; i--) {
            LocalDate date = LocalDate.now().minusDays(i);
            dates.add(date.toString());
            counts.add(dailyCounts.getOrDefault(date, 0L));
        }

        Map<String, Object> result = new HashMap<>();
        result.put("dates", dates);
        result.put("counts", counts);
        result.put("totalTokens", totalTokens);
        result.put("completedTokens", completedTokens);
        return result;
    }

    private User getUserOrThrow(String userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));
    }

    public User getUserById(String userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found with id: " + userId));
    }

    public void addFcmToken(String userId, String fcmToken) {
        User user = getUserOrThrow(userId);
        if (user.getFcmTokens() == null) {
            user.setFcmTokens(new ArrayList<>());
        }
        if (!user.getFcmTokens().contains(fcmToken)) {
            user.getFcmTokens().add(fcmToken);
            userRepository.save(user);
            log.info("FCM token added for user {}", userId);
        }
    }

    public void removeFcmToken(String userId, String fcmToken) {
        User user = getUserOrThrow(userId);
        if (user.getFcmTokens() != null) {
            user.getFcmTokens().remove(fcmToken);
            userRepository.save(user);
            log.info("FCM token removed for user {}", userId);
        }
    }

    public List<UserTokenHistoryDTO> getUserTokenHistoryOptimized(String userId, int days, Pageable pageable) {
        int safeDays = Math.max(days, 1);
        LocalDateTime cutoff = LocalDateTime.now().minusDays(safeDays);

        User user = userRepository.findById(userId).orElse(null);
        String normalizedEmail = (user != null && user.getEmail() != null && !user.getEmail().isBlank())
                ? user.getEmail().trim().toLowerCase() : null;
        String normalizedPhone = (user != null) ? normalizeDigitsForMatch(user.getPhoneNumber()) : null;

        List<Queue> allQueues = queueRepository.findAll();
        List<UserTokenHistoryDTO> matched = new ArrayList<>();

        for (Queue queue : allQueues) {
            if (queue.getTokens() == null) continue;
            for (QueueToken token : queue.getTokens()) {
                if (!isTokenOwnedByUser(token, userId, normalizedEmail, normalizedPhone)) continue;
                LocalDateTime referenceTime = token.getIssuedAt() != null ? token.getIssuedAt() : token.getCompletedAt();
                if (referenceTime != null && referenceTime.isBefore(cutoff)) continue;

                UserTokenHistoryDTO dto = new UserTokenHistoryDTO();
                dto.setTokenId(token.getTokenId());
                dto.setQueueId(queue.getId());
                dto.setServiceName(queue.getServiceName() != null ? queue.getServiceName() : "Queue");
                dto.setPlaceId(queue.getPlaceId());
                dto.setStatus(token.getStatus());
                dto.setIssuedAt(token.getIssuedAt());
                dto.setServedAt(token.getServedAt());
                dto.setCompletedAt(token.getCompletedAt());
                dto.setServiceDurationMinutes(token.getServiceDurationMinutes());
                if (token.getServedAt() != null && token.getIssuedAt() != null) {
                    dto.setWaitTimeMinutes(Math.max(0, Duration.between(token.getIssuedAt(), token.getServedAt()).toMinutes()));
                }
                if (dto.getServiceDurationMinutes() == null && token.getServedAt() != null && token.getCompletedAt() != null) {
                    dto.setServiceDurationMinutes(Math.max(0, Duration.between(token.getServedAt(), token.getCompletedAt()).toMinutes()));
                }
                matched.add(dto);
            }
        }

        if (matched.isEmpty()) {
            return matched;
        }

        // Sort newest first (null timestamps last)
        matched.sort((a, b) -> {
            LocalDateTime ta = a.getIssuedAt() != null ? a.getIssuedAt() : a.getCompletedAt();
            LocalDateTime tb = b.getIssuedAt() != null ? b.getIssuedAt() : b.getCompletedAt();
            if (ta == null && tb == null) return 0;
            if (ta == null) return 1;
            if (tb == null) return -1;
            return tb.compareTo(ta);
        });

        int offset = (int) Math.min(pageable.getOffset(), matched.size());
        int end = Math.min(offset + pageable.getPageSize(), matched.size());
        List<UserTokenHistoryDTO> pageItems = new ArrayList<>(matched.subList(offset, end));

        // Safely resolve place names without crashing on non-ObjectId or deleted places
        Map<String, String> placeNames = new HashMap<>();
        for (UserTokenHistoryDTO dto : pageItems) {
            String pid = dto.getPlaceId();
            if (pid == null || pid.isBlank() || placeNames.containsKey(pid)) continue;
            try {
                Place place = placeService.getPlaceById(pid);
                if (place != null && place.getName() != null) {
                    placeNames.put(pid, place.getName());
                }
            } catch (Exception ignored) {
                placeNames.put(pid, "Unknown Place");
            }
        }

        // Safely load ratings
        Set<String> tokenIds = pageItems.stream()
                .map(UserTokenHistoryDTO::getTokenId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<String, Integer> ratings = new HashMap<>();
        if (!tokenIds.isEmpty()) {
            try {
                for (Feedback fb : feedbackRepository.findByTokenIdIn(tokenIds)) {
                    if (fb != null && fb.getTokenId() != null && fb.getRating() != null) {
                        ratings.putIfAbsent(fb.getTokenId(), fb.getRating());
                    }
                }
            } catch (Exception e) {
                log.warn("Could not enrich token history ratings: {}", e.getMessage());
            }
        }

        pageItems.forEach(dto -> {
            dto.setPlaceName(placeNames.getOrDefault(dto.getPlaceId(), "—"));
            dto.setRating(ratings.get(dto.getTokenId()));
        });

        return pageItems;
    }

    public void updateProfileImage(String userId, String imageUrl) {
        User user = getUserOrThrow(userId);
        user.setProfileImageUrl(imageUrl);
        userRepository.save(user);
        log.info("Profile image updated for user: {}", userId);
    }

}