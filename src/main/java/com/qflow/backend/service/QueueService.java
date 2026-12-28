package com.qflow.backend.service;

import com.qflow.backend.dto.*;
import com.qflow.backend.enums.Role;
import com.qflow.backend.enums.TokenStatus;
import com.qflow.backend.exception.*;
import com.qflow.backend.model.*;
import com.qflow.backend.model.Queue;
import com.qflow.backend.repository.*;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.LocalDateTime;
import java.util.*;
import java.util.stream.Collectors;

@Slf4j
@org.springframework.stereotype.Service
@RequiredArgsConstructor
public class QueueService {

    private final QueueRepository queueRepository;
    private final SimpMessagingTemplate messagingTemplate;
    private final UserRepository userRepository;
    private final PlaceService placeService;
    private final CatalogAccessService catalogAccessService;
    private final ServiceService serviceService;
    private final FeedbackRepository feedbackRepository;
    private final ExportService exportService;
    private final ExportCacheService exportCacheService;
    private final QueueHourlyStatsRepository statsRepository;
    private final AuditLogService auditLogService;
    private final NotificationPreferenceRepository notificationPreferenceRepository;
    private final QRCodeService qrCodeService;
    private final EmailService emailService;
    private final SmsService smsService;

    @Value("${app.frontend-url:https://localhost:5173}")
    private String frontendUrl = "https://localhost:5173";

    private static final java.time.format.DateTimeFormatter COMPLETED_TIME_FORMATTER =
            java.time.format.DateTimeFormatter.ofPattern("dd MMM yyyy, hh:mm a");

    private int getPerTokenServiceMinutes(Queue queue) {
        if (queue != null && queue.getServiceId() != null && serviceService != null) {
            try {
                Service svc = serviceService.getServiceById(queue.getServiceId());
                if (svc != null && svc.getAverageServiceTime() != null && svc.getAverageServiceTime() > 0) {
                    return svc.getAverageServiceTime();
                }
            } catch (Exception ignored) {
                // fallback to default 5 min
            }
        }
        return 5;
    }

    private String formatCurrentServingForMessage(Queue queue) {
        String nowServing = findNowServingToken(queue);
        return (nowServing != null && !nowServing.isBlank()) ? nowServing : "Queue has not started yet";
    }

    private String resolveTrackingUrl(Queue queue, Place place, QueueToken token) {
        String base = (frontendUrl == null || frontendUrl.isBlank()) ? "https://localhost:5173" : frontendUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        if (token != null && !Boolean.TRUE.equals(token.getIsGuest())) {
            return base + "/customer/queue/" + queue.getId();
        }
        if (queue != null && queue.getQrToken() != null && !queue.getQrToken().isBlank()) {
            return base + "/join/queue/" + queue.getQrToken();
        }
        if (place != null && place.getQrToken() != null && !place.getQrToken().isBlank()) {
            return base + "/join/" + place.getQrToken();
        }
        return base + "/customer/queue/" + (queue != null ? queue.getId() : "");
    }

    private String[] resolveRecipientContact(QueueToken token) {
        if (token == null) return new String[]{null, null, "Customer"};
        if (Boolean.TRUE.equals(token.getIsGuest())) {
            return new String[]{
                    token.getGuestEmail(),
                    token.getGuestPhone(),
                    token.getUserName() != null && !token.getUserName().isBlank() ? token.getUserName() : "Customer"
            };
        }
        if (token.getUserId() != null) {
            User user = userRepository.findById(token.getUserId()).orElse(null);
            if (user != null) {
                String name = (token.getUserName() != null && !token.getUserName().isBlank())
                        ? token.getUserName()
                        : (user.getName() != null ? user.getName() : "Customer");
                return new String[]{user.getEmail(), user.getPhoneNumber(), name};
            }
        }
        return new String[]{null, null, token.getUserName() != null ? token.getUserName() : "Customer"};
    }

    private void sendTokenGeneratedNotifications(Queue queue, Place place, QueueToken token, int position) {
        String[] contact = resolveRecipientContact(token);
        String email = contact[0];
        String phone = contact[1];
        String customerName = contact[2];
        String shortId = shortTokenId(token.getTokenId());
        String queueName = queue.getServiceName() != null ? queue.getServiceName() : "Queue";
        String placeName = place != null && place.getName() != null ? place.getName() : queueName;
        String providerName = resolveQueueProviderName(queue);
        String currentServing = formatCurrentServingForMessage(queue);
        int perTokenMinutes = getPerTokenServiceMinutes(queue);
        int peopleAhead = Math.max(position - 1, 0);
        int estimatedWait = peopleAhead * perTokenMinutes;
        String trackingUrl = resolveTrackingUrl(queue, place, token);

        if (emailService != null && email != null && !email.isBlank()) {
            try {
                emailService.sendTokenGeneratedEmail(
                        email, customerName, shortId, queueName, placeName, providerName,
                        currentServing, perTokenMinutes, position, peopleAhead, estimatedWait, trackingUrl
                );
            } catch (Exception e) {
                log.warn("Token generated email failed for {}: {}", shortId, e.getMessage());
            }
        }
        if (smsService != null && phone != null && !phone.isBlank()) {
            try {
                smsService.sendTokenGeneratedSms(
                        phone, customerName, shortId, queueName, placeName,
                        currentServing, perTokenMinutes, position, trackingUrl
                );
            } catch (Exception e) {
                log.warn("Token generated SMS failed for {}: {}", shortId, e.getMessage());
            }
        }
    }

    /**
     * Notifies the #1 waiting token (1 token before serving / next turn) via Email and SMS
     * exactly once. Returns true if the token's nextTurnNotified flag was updated.
     */
    private boolean notifyNextInLineIfNeeded(Queue queue, Place place) {
        List<QueueToken> waiting = sortedWaitingTokens(queue);
        if (waiting.isEmpty()) {
            return false;
        }
        QueueToken next = waiting.get(0);
        if (Boolean.TRUE.equals(next.getNextTurnNotified())) {
            return false;
        }

        String[] contact = resolveRecipientContact(next);
        String email = contact[0];
        String phone = contact[1];
        String customerName = contact[2];
        String shortId = shortTokenId(next.getTokenId());
        String queueName = queue.getServiceName() != null ? queue.getServiceName() : "Queue";
        String placeName = place != null && place.getName() != null ? place.getName() : queueName;
        String providerName = resolveQueueProviderName(queue);
        String currentServing = formatCurrentServingForMessage(queue);
        int perTokenMinutes = getPerTokenServiceMinutes(queue);
        String trackingUrl = resolveTrackingUrl(queue, place, next);

        boolean hasContact = (email != null && !email.isBlank()) || (phone != null && !phone.isBlank());
        if (!hasContact) {
            return false;
        }

        if (emailService != null && email != null && !email.isBlank()) {
            try {
                emailService.sendNextTurnEmail(
                        email, customerName, shortId, queueName, placeName,
                        providerName, currentServing, perTokenMinutes, trackingUrl
                );
            } catch (Exception e) {
                log.warn("Next turn email failed for {}: {}", shortId, e.getMessage());
            }
        }
        if (smsService != null && phone != null && !phone.isBlank()) {
            try {
                smsService.sendNextTurnSms(
                        phone, customerName, shortId, queueName, placeName,
                        currentServing, perTokenMinutes, trackingUrl
                );
            } catch (Exception e) {
                log.warn("Next turn SMS failed for {}: {}", shortId, e.getMessage());
            }
        }
        next.setNextTurnNotified(true);
        return true;
    }

    private void sendTokenCompletedNotifications(Queue queue, Place place, QueueToken token) {
        String[] contact = resolveRecipientContact(token);
        String email = contact[0];
        String phone = contact[1];
        String customerName = contact[2];
        String shortId = shortTokenId(token.getTokenId());
        String queueName = queue.getServiceName() != null ? queue.getServiceName() : "Queue";
        String placeName = place != null && place.getName() != null ? place.getName() : queueName;
        String providerName = resolveQueueProviderName(queue);
        String completedAt = token.getCompletedAt() != null
                ? token.getCompletedAt().format(COMPLETED_TIME_FORMATTER)
                : LocalDateTime.now().format(COMPLETED_TIME_FORMATTER);
        String appUrl = (frontendUrl == null || frontendUrl.isBlank()) ? "https://localhost:5173" : frontendUrl.trim();

        if (emailService != null && email != null && !email.isBlank()) {
            try {
                emailService.sendTokenCompletedEmail(
                        email, customerName, shortId, queueName, placeName, providerName, completedAt, appUrl
                );
            } catch (Exception e) {
                log.warn("Token completed email failed for {}: {}", shortId, e.getMessage());
            }
        }
        if (smsService != null && phone != null && !phone.isBlank()) {
            try {
                smsService.sendTokenCompletedSms(phone, customerName, shortId, queueName, placeName);
            } catch (Exception e) {
                log.warn("Token completed SMS failed for {}: {}", shortId, e.getMessage());
            }
        }
    }

    private static final String GUEST_ID_PREFIX = "GUEST-";

    private boolean isGuestUserId(String userId) {
        return userId == null || userId.startsWith(GUEST_ID_PREFIX);
    }

    private void clearUserActiveTokenIfRegistered(String userId) {
        if (isGuestUserId(userId)) {
            return;
        }
        userRepository.findById(userId).ifPresent(user -> {
            user.setActiveTokenId(null);
            user.setLastQueueJoinTime(null);
            userRepository.save(user);
        });
    }

    private void notifyUserIfRegistered(String userId, String destination, Object payload) {
        if (isGuestUserId(userId)) {
            return;
        }
        messagingTemplate.convertAndSendToUser(userId, destination, payload);
    }

    private String generateTicketCode() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 10).toUpperCase();
    }

    private String shortTokenId(String fullTokenId) {
        if (fullTokenId == null) return "";
        int idx = fullTokenId.indexOf('-');
        return idx == -1 ? fullTokenId : fullTokenId.substring(idx + 1);
    }

    private String resolveProviderName(Place place) {
        if (place == null) return "QFlow Provider";
        String creatorId = place.getCreatedBy() != null ? place.getCreatedBy() : place.getAdminId();
        if (creatorId == null) return "QFlow Provider";
        return userRepository.findById(creatorId)
                .map(User::getName)
                .filter(n -> n != null && !n.isBlank())
                .orElse("QFlow Provider");
    }

    private String findNowServingToken(Queue queue) {
        if (queue == null || queue.getTokens() == null) return null;
        return queue.getTokens().stream()
                .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                .map(t -> shortTokenId(t.getTokenId()))
                .findFirst()
                .orElse(null);
    }

    private int computeEstimatedWaitMinutes(Queue queue) {
        if (queue == null || queue.getTokens() == null) return 0;
        long waitingCount = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                .count();
        int avgServiceTime = 5;
        if (queue.getServiceId() != null) {
            try {
                Service svc = serviceService.getServiceById(queue.getServiceId());
                if (svc != null && svc.getAverageServiceTime() != null && svc.getAverageServiceTime() > 0) {
                    avgServiceTime = svc.getAverageServiceTime();
                }
            } catch (Exception ignored) {
                // fallback to 5 min
            }
        }
        return (int) (waitingCount * avgServiceTime);
    }

    private List<QueueToken> sortedWaitingTokens(Queue queue) {
        return queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                .sorted((t1, t2) -> {
                    int p1 = t1.getPriority() != null ? t1.getPriority() : 0;
                    int p2 = t2.getPriority() != null ? t2.getPriority() : 0;
                    if (p1 != p2) {
                        return Integer.compare(p2, p1);
                    }
                    if (t1.getIssuedAt() == null && t2.getIssuedAt() == null) return 0;
                    if (t1.getIssuedAt() == null) return 1;
                    if (t2.getIssuedAt() == null) return -1;
                    return t1.getIssuedAt().compareTo(t2.getIssuedAt());
                })
                .collect(Collectors.toList());
    }

    private GuestTokenResponse buildGuestTokenResponse(Queue queue, Place place, QueueToken token, boolean includeCode) {
        List<QueueToken> waiting = sortedWaitingTokens(queue);
        Integer position = null;
        if (TokenStatus.WAITING.toString().equals(token.getStatus())) {
            for (int i = 0; i < waiting.size(); i++) {
                if (Objects.equals(waiting.get(i).getTokenId(), token.getTokenId())) {
                    position = i + 1;
                    break;
                }
            }
        }
        int peopleAhead = position != null ? Math.max(position - 1, 0) : 0;
        int waitTime = computeEstimatedWaitMinutes(queue);
        return GuestTokenResponse.builder()
                .tokenId(token.getTokenId())
                .shortTokenId(shortTokenId(token.getTokenId()))
                .queueId(queue.getId())
                .queueName(queue.getServiceName())
                .placeId(place != null ? place.getId() : queue.getPlaceId())
                .placeName(place != null ? place.getName() : null)
                .providerName(resolveQueueProviderName(queue))
                .customerName(token.getUserName())
                .status(token.getStatus())
                .position(position)
                .peopleAhead(peopleAhead)
                .waitingCount(waiting.size())
                .estimatedWaitTime(position != null && waiting.size() > 0
                        ? Math.max(peopleAhead * Math.max(waitTime / waiting.size(), 1), 0)
                        : waitTime)
                .nowServingToken(findNowServingToken(queue))
                .entrySource(token.getEntrySource())
                .issuedAt(token.getIssuedAt())
                .servedAt(token.getServedAt())
                .completedAt(token.getCompletedAt())
                .cancellationReason(token.getCancellationReason())
                .ticketCode(includeCode ? token.getGuestCancelCode() : null)
                .build();
    }

    /** Public place + queue summary returned when a customer scans a place QR code. */
    public PlaceQrInfoDTO getPlaceQrInfo(String qrToken) {
        Place place = placeService.getPlaceByQrToken(qrToken);
        List<Queue> queues = queueRepository.findByPlaceId(place.getId());
        List<PlaceQrInfoDTO.QueueSummary> summaries = queues.stream()
                .map(q -> {
                    long waiting = q.getTokens().stream()
                            .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus())).count();
                    long inService = q.getTokens().stream()
                            .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus())).count();
                    return PlaceQrInfoDTO.QueueSummary.builder()
                            .id(q.getId())
                            .serviceId(q.getServiceId())
                            .serviceName(q.getServiceName())
                            .isActive(Boolean.TRUE.equals(q.getIsActive()))
                            .waitingCount((int) waiting)
                            .inServiceCount((int) inService)
                            .estimatedWaitTime(computeEstimatedWaitMinutes(q))
                            .perTokenMinutes(getPerTokenServiceMinutes(q))
                            .nowServingToken(findNowServingToken(q))
                            .maxCapacity(q.getMaxCapacity())
                            .emergencySupport(Boolean.TRUE.equals(q.getEmergencySupport()))
                            .build();
                })
                .collect(Collectors.toList());

        String contactPhone = place.getContactInfo() != null ? place.getContactInfo().get("phone") : null;
        return PlaceQrInfoDTO.builder()
                .placeId(place.getId())
                .qrToken(place.getQrToken())
                .placeName(place.getName())
                .placeType(place.getType())
                .address(place.getAddress())
                .description(place.getDescription())
                .providerName(resolveProviderName(place))
                .isActive(Boolean.TRUE.equals(place.getIsActive()))
                .contactPhone(contactPhone)
                .queues(summaries)
                .build();
    }

    private String generateUniqueQueueQrToken() {
        if (qrCodeService == null) {
            return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        }
        for (int i = 0; i < 5; i++) {
            String candidate = qrCodeService.generateUniqueQrToken();
            if (queueRepository.findByQrToken(candidate).isEmpty()) {
                return candidate;
            }
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    public String buildQueueJoinUrl(String qrToken) {
        String base = (frontendUrl == null || frontendUrl.isBlank()) ? "https://localhost:5173" : frontendUrl.trim();
        if (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        return base + "/join/queue/" + qrToken;
    }

    private void assignNewQueueQrCode(Queue queue) {
        String token = generateUniqueQueueQrToken();
        queue.setQrToken(token);
        queue.setQrGeneratedAt(LocalDateTime.now());
        if (qrCodeService != null) {
            queue.setQrCodeBase64(qrCodeService.generateQRCodeBase64(buildQueueJoinUrl(token), 400, 400));
        }
    }

    /** Ensures queues created before automatic queue QR generation receive a unique QR code. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue ensureQueueQrCode(Queue queue) {
        if (queue.getQrToken() != null && !queue.getQrToken().isBlank()
                && queue.getQrCodeBase64() != null && !queue.getQrCodeBase64().isBlank()) {
            return queue;
        }
        if (queue.getQrToken() == null || queue.getQrToken().isBlank()) {
            queue.setQrToken(generateUniqueQueueQrToken());
        }
        if (qrCodeService != null) {
            queue.setQrCodeBase64(qrCodeService.generateQRCodeBase64(buildQueueJoinUrl(queue.getQrToken()), 400, 400));
        }
        queue.setQrGeneratedAt(LocalDateTime.now());
        return queueRepository.save(queue);
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue regenerateQueueQrCode(String queueId) {
        Queue queue = getQueueOrThrow(queueId);
        assignNewQueueQrCode(queue);
        Queue saved = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, saved);
        Map<String, Object> details = new HashMap<>();
        details.put("queueId", saved.getId());
        details.put("placeId", saved.getPlaceId());
        auditLogService.logEvent("QUEUE_QR_REGENERATED", "QR code regenerated for queue: " + saved.getServiceName(), details);
        return saved;
    }

    public Queue getQueueByQrToken(String qrToken) {
        return queueRepository.findByQrToken(qrToken)
                .orElseThrow(() -> new ResourceNotFoundException("Queue not found for this QR code"));
    }

    public String resolveQueueProviderName(Queue queue) {
        if (queue == null) return "QFlow Provider";
        if (queue.getProviderId() != null) {
            Optional<User> provider = userRepository.findById(queue.getProviderId());
            if (provider.isPresent() && provider.get().getName() != null && !provider.get().getName().isBlank()) {
                return provider.get().getName();
            }
        }
        Place place = safeGetPlace(queue.getPlaceId());
        return resolveProviderName(place);
    }

    public Place safeGetPlace(String placeId) {
        if (placeId == null || placeService == null) return null;
        try {
            return placeService.getPlaceById(placeId);
        } catch (Exception ignored) {
            return null;
        }
    }

    public byte[] getQueueQrPng(Queue queue) {
        Queue ensured = ensureQueueQrCode(queue);
        if (ensured.getQrCodeBase64() != null && !ensured.getQrCodeBase64().isBlank()) {
            return Base64.getDecoder().decode(ensured.getQrCodeBase64());
        }
        return qrCodeService.generateQRCode(buildQueueJoinUrl(ensured.getQrToken()), 400, 400);
    }

    public byte[] getQueueQrPoster(Queue queue) {
        Queue ensured = ensureQueueQrCode(queue);
        Place place = safeGetPlace(ensured.getPlaceId());
        String placeName = place != null && place.getName() != null ? place.getName() : ensured.getServiceName();
        String providerName = resolveQueueProviderName(ensured);
        String address = place != null ? place.getAddress() : null;
        String title = ensured.getServiceName() != null && !ensured.getServiceName().isBlank()
                ? ensured.getServiceName() + " — " + placeName
                : placeName;
        return qrCodeService.generatePlaceQRPoster(
                buildQueueJoinUrl(ensured.getQrToken()),
                title,
                providerName,
                address,
                ensured.getQrToken()
        );
    }

    /** Public info loaded when a customer scans a specific queue's QR code. */
    public PlaceQrInfoDTO getQueueQrInfo(String qrToken) {
        Queue queue = getQueueByQrToken(qrToken);
        Place place = safeGetPlace(queue.getPlaceId());
        long waiting = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus())).count();
        long inService = queue.getTokens().stream()
                .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus())).count();

        PlaceQrInfoDTO.QueueSummary summary = PlaceQrInfoDTO.QueueSummary.builder()
                .id(queue.getId())
                .serviceId(queue.getServiceId())
                .serviceName(queue.getServiceName())
                .isActive(Boolean.TRUE.equals(queue.getIsActive()))
                .waitingCount((int) waiting)
                .inServiceCount((int) inService)
                .estimatedWaitTime(computeEstimatedWaitMinutes(queue))
                .perTokenMinutes(getPerTokenServiceMinutes(queue))
                .nowServingToken(findNowServingToken(queue))
                .maxCapacity(queue.getMaxCapacity())
                .emergencySupport(Boolean.TRUE.equals(queue.getEmergencySupport()))
                .build();

        String contactPhone = place != null && place.getContactInfo() != null ? place.getContactInfo().get("phone") : null;
        return PlaceQrInfoDTO.builder()
                .placeId(place != null ? place.getId() : queue.getPlaceId())
                .qrToken(queue.getQrToken())
                .placeName(place != null ? place.getName() : queue.getServiceName())
                .placeType(place != null ? place.getType() : "QUEUE")
                .address(place != null ? place.getAddress() : null)
                .description(place != null ? place.getDescription() : null)
                .providerName(resolveQueueProviderName(queue))
                .isActive(place == null || Boolean.TRUE.equals(place.getIsActive()))
                .contactPhone(contactPhone)
                .queues(List.of(summary))
                .build();
    }

    /** Generates a guest token directly in the queue matching the scanned queue QR token. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse addGuestTokenByQueueQr(String qrToken, GuestJoinQrRequest request) {
        return addGuestTokenByQueueQr(qrToken, request, null);
    }

    /** Generates a token directly in the queue matching the scanned queue QR token, linked to the authenticated user when present. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse addGuestTokenByQueueQr(String qrToken, GuestJoinQrRequest request, String authenticatedUserId) {
        Queue queue = getQueueByQrToken(qrToken);
        Place place = safeGetPlace(queue.getPlaceId());
        if (place != null && Boolean.FALSE.equals(place.getIsActive())) {
            throw new QueueInactiveException("This place is currently closed.");
        }
        return addGuestTokenToQueue(place, queue, request, "QR_GUEST", authenticatedUserId);
    }

    public GuestTokenResponse getGuestTicketStatusByQueueQr(String qrToken, String tokenId) {
        Queue queue = getQueueByQrToken(qrToken);
        Place place = safeGetPlace(queue.getPlaceId());
        QueueToken token = queue.getTokens().stream()
                .filter(t -> Objects.equals(t.getTokenId(), tokenId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Token not found for this queue"));
        return buildGuestTokenResponse(queue, place, token, false);
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse cancelGuestTokenByQueueQr(String qrToken, String tokenId, String ticketCode) {
        Queue queue = getQueueByQrToken(qrToken);
        Place place = safeGetPlace(queue.getPlaceId());
        QueueToken token = queue.getTokens().stream()
                .filter(t -> Objects.equals(t.getTokenId(), tokenId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Token not found for this queue"));
        if (ticketCode == null
                || token.getGuestCancelCode() == null
                || !token.getGuestCancelCode().equalsIgnoreCase(ticketCode.trim())) {
            throw new AccessDeniedException("Invalid ticket verification code");
        }
        if (!TokenStatus.WAITING.toString().equals(token.getStatus())) {
            throw new IllegalStateException("Only waiting tokens can be cancelled");
        }
        token.setStatus(TokenStatus.CANCELLED.toString());
        token.setCancellationReason("Cancelled by customer");
        token.setCompletedAt(LocalDateTime.now());
        queue.setEstimatedWaitTime(computeEstimatedWaitMinutes(queue));
        Queue updated = queueRepository.save(queue);
        broadcastQueueUpdate(queue.getId(), updated);
        return buildGuestTokenResponse(updated, place, token, false);
    }

    /** Generates a queue token for a guest who scanned a place QR code and submitted name, phone, and email. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse addGuestTokenByPlaceQr(String qrToken, GuestJoinQrRequest request) {
        return addGuestTokenByPlaceQr(qrToken, request, null);
    }

    /** Generates a queue token via place QR code, linked to the authenticated user when present. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse addGuestTokenByPlaceQr(String qrToken, GuestJoinQrRequest request, String authenticatedUserId) {
        Place place = placeService.getPlaceByQrToken(qrToken);
        if (Boolean.FALSE.equals(place.getIsActive())) {
            throw new QueueInactiveException("This place is currently closed.");
        }
        if (request.getQueueId() == null || request.getQueueId().isBlank()) {
            throw new IllegalArgumentException("Queue ID is required");
        }

        Queue queue = getQueueOrThrow(request.getQueueId());
        if (!Objects.equals(queue.getPlaceId(), place.getId())) {
            throw new IllegalArgumentException("Selected queue does not belong to this place.");
        }
        return addGuestTokenToQueue(place, queue, request, "QR_GUEST", authenticatedUserId);
    }

    private GuestTokenResponse addGuestTokenToQueue(Place place, Queue queue, GuestJoinQrRequest request, String entrySource, String authenticatedUserId) {
        if (!Boolean.TRUE.equals(queue.getIsActive())) {
            throw new QueueInactiveException("This queue is currently paused by the provider.");
        }

        String normalizedPhone = request.getPhone().trim().replaceAll("\\s+", "");
        String normalizedEmail = request.getEmail().trim().toLowerCase();

        // Prevent duplicate active tokens for the same user, phone, or email in this queue
        Optional<QueueToken> existingActive = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus())
                        || TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                .filter(t -> (authenticatedUserId != null && Objects.equals(t.getUserId(), authenticatedUserId))
                        || (t.getGuestPhone() != null && normalizedPhone.equalsIgnoreCase(t.getGuestPhone().replaceAll("\\s+", "")))
                        || (t.getGuestEmail() != null && normalizedEmail.equalsIgnoreCase(t.getGuestEmail())))
                .findFirst();

        if (existingActive.isPresent()) {
            throw new UserAlreadyInQueueException(
                    "You already have an active token (" + shortTokenId(existingActive.get().getTokenId())
                            + ") in this queue."
            );
        }

        long activeCount = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus())
                        || TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                .count();
        if (queue.getMaxCapacity() != null && activeCount >= queue.getMaxCapacity()) {
            throw new QueueFullException("Queue has reached its maximum capacity. Please try again later.");
        }

        int nextToken = (queue.getTokenCounter() != null ? queue.getTokenCounter() : 0) + 1;
        queue.setTokenCounter(nextToken);
        String tokenId = queue.getId() + "-T-" + String.format("%03d", nextToken);

        boolean isLinkedUser = authenticatedUserId != null && !authenticatedUserId.isBlank();
        String tokenUserId = isLinkedUser ? authenticatedUserId : GUEST_ID_PREFIX + UUID.randomUUID();
        QueueToken token = new QueueToken(tokenId, tokenUserId, request.getName().trim(),
                TokenStatus.WAITING.toString(), LocalDateTime.now());
        token.setIsGuest(!isLinkedUser);
        token.setGuestPhone(request.getPhone().trim());
        token.setGuestEmail(normalizedEmail);
        token.setEntrySource(entrySource);
        token.setGuestCancelCode(generateTicketCode());

        if ((request.getPurpose() != null && !request.getPurpose().isBlank())
                || (request.getNotes() != null && !request.getNotes().isBlank())) {
            UserQueueDetails details = new UserQueueDetails();
            details.setPurpose(request.getPurpose() != null ? request.getPurpose().trim() : null);
            details.setNotes(request.getNotes() != null ? request.getNotes().trim() : null);
            details.setIsPrivate(false);
            details.setVisibleToProvider(true);
            details.setVisibleToAdmin(true);
            token.setUserDetails(details);
        }

        queue.getTokens().add(token);
        queue.setEstimatedWaitTime(computeEstimatedWaitMinutes(queue));
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queue.getId(), updatedQueue);

        GuestTokenResponse response = buildGuestTokenResponse(updatedQueue, place, token, true);
        int position = response.getPosition() != null ? response.getPosition() : 1;

        // 1) Always send Token Generated confirmation (shows currently serving OR "Queue has not started yet" + 1-token time)
        sendTokenGeneratedNotifications(updatedQueue, place, token, position);

        // 2) If this customer is ALSO the very next turn (#1 waiting), send Next Turn email & SMS too!
        if (notifyNextInLineIfNeeded(updatedQueue, place)) {
            updatedQueue = queueRepository.save(updatedQueue);
        }

        Map<String, Object> auditDetails = new HashMap<>();
        auditDetails.put("queueId", queue.getId());
        auditDetails.put("placeId", place != null ? place.getId() : queue.getPlaceId());
        auditDetails.put("tokenId", tokenId);
        auditDetails.put("entrySource", entrySource);
        auditLogService.logEvent("GUEST_QUEUE_JOIN", "Guest joined queue via QR code", auditDetails);

        return response;
    }

    /** Public live ticket status lookup for a guest token at the scanned place. */
    public GuestTokenResponse getGuestTicketStatus(String qrToken, String tokenId) {
        Place place = placeService.getPlaceByQrToken(qrToken);
        List<Queue> queues = queueRepository.findByPlaceId(place.getId());
        for (Queue queue : queues) {
            Optional<QueueToken> match = queue.getTokens().stream()
                    .filter(t -> Objects.equals(t.getTokenId(), tokenId))
                    .findFirst();
            if (match.isPresent()) {
                return buildGuestTokenResponse(queue, place, match.get(), false);
            }
        }
        throw new ResourceNotFoundException("Token not found for this place");
    }

    /** Allows a guest to cancel their own waiting token using the secret ticketCode issued on join. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public GuestTokenResponse cancelGuestToken(String qrToken, String tokenId, String ticketCode) {
        Place place = placeService.getPlaceByQrToken(qrToken);
        List<Queue> queues = queueRepository.findByPlaceId(place.getId());
        for (Queue queue : queues) {
            Optional<QueueToken> match = queue.getTokens().stream()
                    .filter(t -> Objects.equals(t.getTokenId(), tokenId))
                    .findFirst();
            if (match.isPresent()) {
                QueueToken token = match.get();
                if (ticketCode == null
                        || token.getGuestCancelCode() == null
                        || !token.getGuestCancelCode().equalsIgnoreCase(ticketCode.trim())) {
                    throw new AccessDeniedException("Invalid ticket verification code");
                }
                if (!TokenStatus.WAITING.toString().equals(token.getStatus())) {
                    throw new IllegalStateException("Only waiting tokens can be cancelled");
                }
                token.setStatus(TokenStatus.CANCELLED.toString());
                token.setCancellationReason("Cancelled by customer");
                token.setCompletedAt(LocalDateTime.now());
                queue.setEstimatedWaitTime(computeEstimatedWaitMinutes(queue));
                Queue updated = queueRepository.save(queue);
                broadcastQueueUpdate(queue.getId(), updated);
                return buildGuestTokenResponse(updated, place, token, false);
            }
        }
        throw new ResourceNotFoundException("Token not found for this place");
    }

    /** Manually creates a walk-in token for a customer who has no phone or prefers desk check-in. */
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueToken addManualToken(String queueId, ManualTokenRequest request, String requesterId) {
        Queue queue = getQueueOrThrow(queueId);

        long activeCount = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus())
                        || TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                .count();
        if (queue.getMaxCapacity() != null && activeCount >= queue.getMaxCapacity()) {
            throw new QueueFullException("Queue has reached its maximum capacity. Please try again later.");
        }

        boolean emergency = Boolean.TRUE.equals(request.getIsEmergency())
                && Boolean.TRUE.equals(queue.getEmergencySupport());

        int nextToken = (queue.getTokenCounter() != null ? queue.getTokenCounter() : 0) + 1;
        queue.setTokenCounter(nextToken);
        String prefix = emergency ? "-E-" : "-T-";
        String tokenId = queue.getId() + prefix + String.format("%03d", nextToken);

        QueueToken token = new QueueToken(tokenId, GUEST_ID_PREFIX + UUID.randomUUID(), request.getName().trim(),
                TokenStatus.WAITING.toString(), LocalDateTime.now());
        token.setIsGuest(true);
        token.setEntrySource("MANUAL");
        if (request.getPhone() != null && !request.getPhone().isBlank()) {
            token.setGuestPhone(request.getPhone().trim());
        }
        if (request.getEmail() != null && !request.getEmail().isBlank()) {
            token.setGuestEmail(request.getEmail().trim().toLowerCase());
        }
        if (emergency) {
            token.setIsEmergency(true);
            token.setPriority(queue.getEmergencyPriorityWeight() != null ? queue.getEmergencyPriorityWeight() : 10);
            token.setEmergencyDetails(request.getPurpose() != null ? request.getPurpose().trim() : "Walk-in emergency");
        }
        if ((request.getPurpose() != null && !request.getPurpose().isBlank())
                || (request.getNotes() != null && !request.getNotes().isBlank())) {
            UserQueueDetails details = new UserQueueDetails();
            details.setPurpose(request.getPurpose() != null ? request.getPurpose().trim() : null);
            details.setNotes(request.getNotes() != null ? request.getNotes().trim() : null);
            details.setIsPrivate(false);
            details.setVisibleToProvider(true);
            details.setVisibleToAdmin(true);
            token.setUserDetails(details);
        }

        queue.getTokens().add(token);
        queue.setEstimatedWaitTime(computeEstimatedWaitMinutes(queue));
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queue.getId(), updatedQueue);

        Place place = safeGetPlace(updatedQueue.getPlaceId());
        GuestTokenResponse resp = buildGuestTokenResponse(updatedQueue, place, token, false);
        int position = resp.getPosition() != null ? resp.getPosition() : 1;
        sendTokenGeneratedNotifications(updatedQueue, place, token, position);
        if (notifyNextInLineIfNeeded(updatedQueue, place)) {
            queueRepository.save(updatedQueue);
        }

        Map<String, Object> auditDetails = new HashMap<>();
        auditDetails.put("queueId", queueId);
        auditDetails.put("tokenId", tokenId);
        auditDetails.put("issuedBy", requesterId);
        auditDetails.put("entrySource", "MANUAL");
        auditLogService.logEvent("MANUAL_TOKEN_CREATED", "Provider manually generated walk-in token", auditDetails);

        return token;
    }

    private User getUserOrThrow(String userId) {
        return userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found with id: " + userId));
    }

    public LocalDateTime getLastQueueJoinTime(String userId) {
        User user = getUserOrThrow(userId);
        return user.getLastQueueJoinTime();
    }

    public boolean canUserJoinQueue(String userId) {
        User user = getUserOrThrow(userId);
        return user.getActiveTokenId() == null;
    }

    private boolean hasActiveQueueParticipation(String userId) {
        return !canUserJoinQueue(userId);
    }

    private Queue getQueueOrThrow(String queueId) {
        return queueRepository.findById(queueId)
                .orElseThrow(() -> {
                    log.error("Queue not found with id {}", queueId);
                    return new ResourceNotFoundException("Queue not found with id " + queueId);
                });
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueToken addNewTokenWithDetails(String queueId, String userId, TokenRequestDTO tokenRequest) {
        Queue queue = getQueueOrThrow(queueId);

        if (!queue.getIsActive()) {
            log.warn("Inactive queue join attempt: queueId={}", queueId);
            throw new QueueInactiveException("Provider is on break. Queue temporarily unavailable.");
        }

        if (hasActiveQueueParticipation(userId)) {
            throw new UserAlreadyInQueueException("You can only join one queue at a time. Please complete or cancel your current queue participation.");
        }

        boolean hasActiveToken = queue.getTokens().stream()
                .anyMatch(token -> Objects.equals(token.getUserId(), userId) &&
                        (TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                                TokenStatus.IN_SERVICE.toString().equals(token.getStatus())));

        if (hasActiveToken) {
            throw new UserAlreadyInQueueException("User already has an active token in this queue");
        }

        long waitingAndInServiceTokens = queue.getTokens().stream()
                .filter(token -> TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                        TokenStatus.IN_SERVICE.toString().equals(token.getStatus()))
                .count();

        if (queue.getMaxCapacity() != null && waitingAndInServiceTokens >= queue.getMaxCapacity()) {
            throw new IllegalStateException("Queue has reached its maximum capacity. Please try again later.");
        }

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        int nextToken = queue.getTokenCounter() + 1;
        queue.setTokenCounter(nextToken);
        // Globally unique token ID: queueId + "-T-" + counter
        String tokenId = queueId + "-T-" + String.format("%03d", nextToken);

        UserQueueDetails userDetails = new UserQueueDetails();
        userDetails.setPurpose(tokenRequest.getPurpose());
        userDetails.setCondition(tokenRequest.getCondition());
        userDetails.setNotes(tokenRequest.getNotes());
        userDetails.setCustomFields(tokenRequest.getCustomFields());
        userDetails.setIsPrivate(tokenRequest.getIsPrivate());
        userDetails.setVisibleToProvider(tokenRequest.getVisibleToProvider());
        userDetails.setVisibleToAdmin(tokenRequest.getVisibleToAdmin());

        QueueToken token = new QueueToken(tokenId, userId, user.getName(), TokenStatus.WAITING.toString(), LocalDateTime.now());
        token.setUserDetails(userDetails);

        queue.getTokens().add(token);
        user.setActiveTokenId(tokenId);
        user.setLastQueueJoinTime(LocalDateTime.now());
        userRepository.save(user);

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.debug("Token {} with user details added to queueId={}", tokenId, queueId);
        return token;
    }

    public UserDetailsResponseDTO getUserDetailsForToken(String queueId, String tokenId, String requesterId, Role requesterRole) {
        Queue queue = getQueueOrThrow(queueId);

        QueueToken token = queue.getTokens().stream()
                .filter(t -> t.getTokenId().equals(tokenId))
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException("Token not found"));

        User requester = userRepository.findById(requesterId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        boolean canViewDetails = false;

        if (requesterRole == Role.ADMIN) {
            canViewDetails = token.getUserDetails() == null ||
                    token.getUserDetails().getVisibleToAdmin() == null ||
                    token.getUserDetails().getVisibleToAdmin();
        } else if (requesterRole == Role.PROVIDER && queue.getProviderId().equals(requesterId)) {
            canViewDetails = token.getUserDetails() == null ||
                    token.getUserDetails().getVisibleToProvider() == null ||
                    token.getUserDetails().getVisibleToProvider();
        } else if (requesterId.equals(token.getUserId())) {
            canViewDetails = true;
        }

        if (!canViewDetails) {
            throw new AccessDeniedException("You don't have permission to view these details");
        }

        UserDetailsResponseDTO response = new UserDetailsResponseDTO();
        response.setUserId(token.getUserId());
        response.setUserName(token.getUserName());
        response.setDetailsVisible(canViewDetails);
        response.setIsGuest(Boolean.TRUE.equals(token.getIsGuest()));
        response.setEntrySource(token.getEntrySource() != null ? token.getEntrySource() : "APP");
        response.setIssuedAt(token.getIssuedAt());
        response.setStatus(token.getStatus());

        if (canViewDetails) {
            if (Boolean.TRUE.equals(token.getIsGuest())) {
                response.setPhone(token.getGuestPhone());
                response.setEmail(token.getGuestEmail());
            } else if (token.getUserId() != null) {
                userRepository.findById(token.getUserId()).ifPresent(u -> {
                    response.setPhone(u.getPhoneNumber());
                    response.setEmail(u.getEmail());
                    if (response.getUserName() == null || response.getUserName().isBlank()) {
                        response.setUserName(u.getName());
                    }
                });
            }
        }

        if (token.getUserDetails() != null && canViewDetails) {
            boolean isPrivate = token.getUserDetails().getIsPrivate() != null &&
                    token.getUserDetails().getIsPrivate();

            if (!isPrivate) {
                response.setPurpose(token.getUserDetails().getPurpose());
                response.setCondition(token.getUserDetails().getCondition());
                response.setNotes(token.getUserDetails().getNotes());
                response.setCustomFields(token.getUserDetails().getCustomFields());
            }
        }

        return response;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueResetResponseDTO resetQueueWithOptions(String queueId, QueueResetRequestDTO resetRequest, String requesterId) {
        Queue queue = getQueueOrThrow(queueId);

        User requester = userRepository.findById(requesterId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));

        boolean canReset = requester.getRole() == Role.ADMIN ||
                (requester.getRole() == Role.PROVIDER && queue.getProviderId().equals(requesterId));

        if (!canReset) {
            throw new AccessDeniedException("You don't have permission to reset this queue");
        }

        QueueResetResponseDTO response = new QueueResetResponseDTO();

        if (resetRequest.getPreserveData() != null && resetRequest.getPreserveData()) {
            try {
                byte[] exportData = exportService.exportQueueToPdf(queue,
                        resetRequest.getReportType() != null ? resetRequest.getReportType() : "full",
                        resetRequest.getIncludeUserDetails());

                String exportId = "export-" + System.currentTimeMillis() + "-" + queueId;
                String filename = String.format("queue-reset-%s-%s.%s",
                        queue.getServiceName().replaceAll("\\s+", "-"),
                        System.currentTimeMillis(),
                        resetRequest.getReportType() != null && resetRequest.getReportType().equals("excel") ? "xlsx" : "pdf"
                );
                exportCacheService.saveExport(exportId, exportData, filename, queueId, resetRequest.getReportType(), "pdf");
                log.info("Queue data exported for queue {} with ID {}", queueId, exportId);

                response.setExportFileUrl("/export/exports/" + exportId);
            } catch (Exception e) {
                log.error("Failed to export queue data before reset: {}", e.getMessage());
                throw new RuntimeException("Failed to export queue data: " + e.getMessage());
            }
        }

        int tokensReset = queue.getTokens().size();

        Set<String> affectedUserIds = queue.getTokens().stream()
                .map(QueueToken::getUserId)
                .collect(Collectors.toSet());

        queue.getTokens().clear();
        queue.setTokenCounter(0);
        queue.setCurrentPosition(0);
        queue.setStartTime(LocalDateTime.now());

        if (queue.getStatistics() != null) {
            queue.getStatistics().setDailyUsersServed(0);
        }

        queueRepository.save(queue);
        broadcastQueueUpdate(queueId, queue);

        affectedUserIds.forEach(this::clearUserActiveTokenIfRegistered);

        response.setSuccess(true);
        response.setMessage("Queue reset successfully");
        // After queue is reset/cleared, delete preferences
        notificationPreferenceRepository.deleteByQueueId(queueId);
        response.setTokensReset(tokensReset);

        log.info("Queue {} reset by user {}, {} tokens cleared", queueId, requesterId, tokensReset);
        return response;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueToken addNewToken(String queueId, String userId) {
        Queue queue = getQueueOrThrow(queueId);

        if (!queue.getIsActive()) {
            log.warn("Inactive queue join attempt: queueId={}", queueId);
            throw new QueueInactiveException("Provider is on break. Queue temporarily unavailable.");
        }

        if (hasActiveQueueParticipation(userId)) {
            throw new UserAlreadyInQueueException("You can only join one queue at a time. Please complete or cancel your current queue participation.");
        }

        boolean hasActiveToken = queue.getTokens().stream()
                .anyMatch(token -> Objects.equals(token.getUserId(), userId) &&
                        (TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                                TokenStatus.IN_SERVICE.toString().equals(token.getStatus())));

        if (hasActiveToken) {
            throw new UserAlreadyInQueueException("User already has an active token in this queue");
        }

        long waitingAndInServiceTokens = queue.getTokens().stream()
                .filter(token -> TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                        TokenStatus.IN_SERVICE.toString().equals(token.getStatus()))
                .count();

        if (queue.getMaxCapacity() != null && waitingAndInServiceTokens >= queue.getMaxCapacity()) {
            throw new QueueFullException("Queue has reached its maximum capacity. Please try again later.");
        }

        int nextToken = queue.getTokenCounter() + 1;
        queue.setTokenCounter(nextToken);
        String tokenId = queueId + "-T-" + String.format("%03d", nextToken);

        User user = getUserOrThrow(userId);
        QueueToken token = new QueueToken(tokenId, userId, user.getName(), TokenStatus.WAITING.toString(), LocalDateTime.now());
        token.setIsGuest(false);
        token.setEntrySource("APP");
        queue.getTokens().add(token);

        user.setActiveTokenId(tokenId);
        user.setLastQueueJoinTime(LocalDateTime.now());
        userRepository.save(user);

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.debug("Token {} added to queueId={}", tokenId, queueId);

        Map<String, Object> details = new HashMap<>();
        details.put("queueId", queueId);
        details.put("tokenId", token.getTokenId());
        details.put("userId", userId);
        auditLogService.logEvent("QUEUE_JOIN", "User joined queue", details);

        return token;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueToken addGroupToken(String queueId, String userId, List<QueueToken.GroupMember> groupMembers) {
        Queue queue = getQueueOrThrow(queueId);

        if (!queue.getIsActive()) {
            log.warn("Inactive queue join attempt: queueId={}", queueId);
            throw new QueueInactiveException("Provider is on break. Queue temporarily unavailable.");
        }

        if (!queue.getSupportsGroupToken()) {
            throw new UnsupportedOperationException("This queue does not support group tokens");
        }

        boolean hasActiveToken = queue.getTokens().stream()
                .anyMatch(token -> Objects.equals(token.getUserId(), userId) &&
                        (TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                                TokenStatus.IN_SERVICE.toString().equals(token.getStatus())));

        if (hasActiveToken) {
            throw new UserAlreadyInQueueException("User already has an active token in this queue");
        }

        long waitingAndInServiceTokens = queue.getTokens().stream()
                .filter(token -> TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                        TokenStatus.IN_SERVICE.toString().equals(token.getStatus()))
                .count();

        if (queue.getMaxCapacity() != null && waitingAndInServiceTokens >= queue.getMaxCapacity()) {
            throw new IllegalStateException("Queue has reached its maximum capacity. Please try again later.");
        }

        if (groupMembers == null || groupMembers.size() < 2) {
            throw new IllegalArgumentException("Group must have at least 2 members");
        }

        int nextToken = queue.getTokenCounter() + 1;
        queue.setTokenCounter(nextToken);
        String tokenId = queueId + "-G-" + String.format("%03d", nextToken);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        QueueToken token = new QueueToken(tokenId, userId, user.getName(), TokenStatus.WAITING.toString(),
                LocalDateTime.now(), groupMembers, groupMembers.size());

        queue.getTokens().add(token);
        user.setActiveTokenId(tokenId);
        user.setLastQueueJoinTime(LocalDateTime.now());
        userRepository.save(user);

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.debug("Group token {} added to queueId={} with {} members", tokenId, queueId, groupMembers.size());
        Map<String, Object> details = new HashMap<>();
        details.put("queueId", queueId);
        details.put("tokenId", token.getTokenId());
        details.put("userId", userId);
        auditLogService.logEvent("QUEUE_JOIN", "User joined queue with group", details);

        return token;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public QueueToken addEmergencyToken(String queueId, String userId, String emergencyDetails) {
        Queue queue = getQueueOrThrow(queueId);

        if (!queue.getIsActive()) {
            log.warn("Inactive queue join attempt: queueId={}", queueId);
            throw new QueueInactiveException("Provider is on break. Queue temporarily unavailable.");
        }

        if (!queue.getEmergencySupport()) {
            throw new UnsupportedOperationException("This queue does not support emergency tokens");
        }

        if (hasActiveQueueParticipation(userId)) {
            throw new UserAlreadyInQueueException("You can only join one queue at a time");
        }

        long waitingAndInServiceTokens = queue.getTokens().stream()
                .filter(token -> TokenStatus.WAITING.toString().equals(token.getStatus()) ||
                        TokenStatus.IN_SERVICE.toString().equals(token.getStatus()))
                .count();

        if (queue.getMaxCapacity() != null && waitingAndInServiceTokens >= queue.getMaxCapacity()) {
            throw new IllegalStateException("Queue has reached its maximum capacity. Please try again later.");
        }

        int nextToken = queue.getTokenCounter() + 1;
        queue.setTokenCounter(nextToken);
        String tokenId = queueId + "-E-" + String.format("%03d", nextToken);

        User user = userRepository.findById(userId)
                .orElseThrow(() -> new RuntimeException("User not found"));

        QueueToken token;
        if (queue.getAutoApproveEmergency()) {
            token = new QueueToken(tokenId, userId, user.getName(), TokenStatus.WAITING.toString(),
                    LocalDateTime.now(), emergencyDetails, queue.getEmergencyPriorityWeight());
            queue.getTokens().add(token);
            user.setActiveTokenId(tokenId);
            user.setLastQueueJoinTime(LocalDateTime.now());
            userRepository.save(user);
        } else {
            token = new QueueToken(tokenId, userId, user.getName(), TokenStatus.PENDING.toString(),
                    LocalDateTime.now(), emergencyDetails, queue.getEmergencyPriorityWeight());
            queue.getPendingEmergencyTokens().add(token);
        }
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.debug("Emergency token {} added to queueId={}", tokenId, queueId);
        Map<String, Object> details = new HashMap<>();
        details.put("queueId", queueId);
        details.put("tokenId", token.getTokenId());
        details.put("userId", userId);
        auditLogService.logEvent("QUEUE_JOIN", "User's Emergency Token Added to Queue", details);

        return token;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue approveEmergencyToken(String queueId, String tokenId, boolean approve, String reason) {
        Queue queue = getQueueOrThrow(queueId);

        Optional<QueueToken> pendingToken = queue.getPendingEmergencyTokens().stream()
                .filter(t -> t.getTokenId().equals(tokenId))
                .findFirst();

        if (pendingToken.isEmpty()) {
            throw new ResourceNotFoundException("Pending emergency token not found");
        }

        QueueToken token = pendingToken.get();

        if (approve) {
            token.setStatus(TokenStatus.WAITING.toString());
            queue.getTokens().add(token);

            User user = getUserOrThrow(token.getUserId());
            user.setActiveTokenId(tokenId);
            user.setLastQueueJoinTime(LocalDateTime.now());
            userRepository.save(user);

            messagingTemplate.convertAndSendToUser(
                    token.getUserId(),
                    "/queue/emergency-approved",
                    Map.of(
                            "tokenId", tokenId,
                            "queueId", queueId,
                            "approved", true,
                            "message", "Your emergency token has been approved"
                    )
            );
        } else {
            messagingTemplate.convertAndSendToUser(
                    token.getUserId(),
                    "/queue/emergency-approved",
                    Map.of(
                            "tokenId", tokenId,
                            "queueId", queueId,
                            "approved", false,
                            "message", reason != null ? reason : "Your emergency request was rejected"
                    )
            );
        }

        queue.getPendingEmergencyTokens().removeIf(t -> t.getTokenId().equals(tokenId));

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        return updatedQueue;
    }

    public List<QueueToken> getPendingEmergencyTokens(String queueId) {
        Queue queue = getQueueOrThrow(queueId);
        return queue.getPendingEmergencyTokens();
    }

    private void broadcastQueueUpdate(String queueId, Queue queue) {
        messagingTemplate.convertAndSend("/topic/queues/" + queueId, queue);
        messagingTemplate.convertAndSend("/topic/queues", queue);
        messagingTemplate.convertAndSend("/topic/places/" + queue.getPlaceId() + "/queues", queue);
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue serveNextToken(String queueId) {
        Queue queue = getQueueOrThrow(queueId);

        // Complete previous in-service token, if any
        Optional<QueueToken> previousInService = queue.getTokens().stream()
                .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                .findFirst();

        Place place = safeGetPlace(queue.getPlaceId());
        previousInService.ifPresent(inServiceToken -> {
            inServiceToken.setStatus(TokenStatus.COMPLETED.toString());
            inServiceToken.setCompletedAt(LocalDateTime.now());
            log.info("Completed previous in-service token: {}", inServiceToken.getTokenId());

            // Clear the user's active token if registered (skip guest/walk-in tokens)
            clearUserActiveTokenIfRegistered(inServiceToken.getUserId());
            sendTokenCompletedNotifications(queue, place, inServiceToken);
        });

        // Find next waiting token (with highest priority)
        Optional<QueueToken> nextToken = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                .max((t1, t2) -> Integer.compare(t1.getPriority(), t2.getPriority()));

        if (nextToken.isPresent()) {
            QueueToken token = nextToken.get();
            token.setStatus(TokenStatus.IN_SERVICE.toString());
            token.setServedAt(LocalDateTime.now());

            // Notify whoever just moved to #1 waiting (next turn after the newly serving token)
            notifyNextInLineIfNeeded(queue, place);

            Queue updatedQueue = queueRepository.save(queue);
            broadcastQueueUpdate(queueId, updatedQueue);
            log.info("Token {} moved to IN_SERVICE", token.getTokenId());

            Map<String, Object> details = new HashMap<>();
            details.put("queueId", queueId);
            details.put("tokenId", token.getTokenId());
            auditLogService.logEvent("TOKEN_SERVED", "Token moved to IN_SERVICE", details);


            return updatedQueue;
        }

        if (previousInService.isPresent()) {
            Queue updatedQueue = queueRepository.save(queue);
            broadcastQueueUpdate(queueId, updatedQueue);
            return updatedQueue;
        }

        log.info("No waiting tokens in queueId={}", queueId);
        return queue;
    }

    private void createFeedbackOpportunity(QueueToken token, Queue queue) {
        try {
            Optional<Feedback> existingFeedback = feedbackRepository.findByTokenId(token.getTokenId());
            if (existingFeedback.isPresent()) {
                return;
            }

            Feedback feedback = new Feedback(
                    queue.getId(),
                    token.getTokenId(),
                    token.getUserId(),
                    queue.getProviderId(),
                    queue.getPlaceId(),
                    queue.getServiceId()
            );

            feedbackRepository.save(feedback);
            log.info("Feedback opportunity created for token: {}", token.getTokenId());
        } catch (Exception e) {
            log.error("Error creating feedback opportunity: {}", e.getMessage());
        }
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue setQueueActiveStatus(String queueId, boolean active) {
        Queue queue = getQueueOrThrow(queueId);
        queue.setIsActive(active);
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);
        log.info("Queue {} active status changed to {}", queueId, active);
        return updatedQueue;
    }

    @Scheduled(fixedRate = 30000)
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public void updateAllQueueWaitTimes() {
        log.info("🕐 Updating estimated wait times for all queues");
        List<Queue> allQueues = queueRepository.findAll();

        for (Queue queue : allQueues) {
            try {
                int waitingTokens = (int) queue.getTokens().stream()
                        .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                        .count();

                int estimatedWaitTime = waitingTokens * 5;
                queue.setEstimatedWaitTime(estimatedWaitTime);

                queueRepository.save(queue);

                if (queue.getIsActive()) {
                    broadcastQueueUpdate(queue.getId(), queue);
                }
            } catch (Exception e) {
                log.error("Error updating wait time for queue {}: {}", queue.getId(), e.getMessage());
            }
        }
    }

    @CacheEvict(value = "queuesByPlace", key = "#placeId")
    public Queue createNewQueue(String providerId, String serviceName, String placeId, String serviceId) {
        log.info("Creating queue for providerId={}, serviceName={}, placeId={}, serviceId={}",
                providerId, serviceName, placeId, serviceId);

        Queue newQueue = new Queue(providerId, serviceName, placeId, serviceId);
        assignNewQueueQrCode(newQueue);
        return queueRepository.save(newQueue);
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue createNewQueue(String providerId, String serviceName, String placeId, String serviceId,
                                Integer maxCapacity, Boolean supportsGroupToken, Boolean emergencySupport,
                                Integer emergencyPriorityWeight, Boolean requiresEmergencyApproval,
                                Boolean autoApproveEmergency) {
        log.info("Creating queue with advanced settings for providerId={}", providerId);

        User provider = userRepository.findById(providerId)
                .orElseThrow(() -> new RuntimeException("Provider not found"));

        Place place = placeService.getPlaceById(placeId);
        if (place == null) {
            throw new RuntimeException("Place not found");
        }

        if (!catalogAccessService.canRunQueueAt(provider, place)) {
            throw new com.qflow.backend.exception.AccessDeniedException("Provider does not have access to this place");
        }

        Service service = serviceService.getServiceById(serviceId);
        if (service == null) {
            throw new RuntimeException("Service not found");
        }

        if (!service.getPlaceId().equals(placeId)) {
            throw new RuntimeException("Service does not belong to the selected place");
        }

        Queue newQueue = new Queue(providerId, serviceName, placeId, serviceId);
        newQueue.setMaxCapacity(maxCapacity);
        newQueue.setSupportsGroupToken(supportsGroupToken != null ? supportsGroupToken : false);
        newQueue.setEmergencySupport(emergencySupport != null ? emergencySupport : false);
        newQueue.setEmergencyPriorityWeight(emergencyPriorityWeight != null ? emergencyPriorityWeight : 10);
        newQueue.setRequiresEmergencyApproval(requiresEmergencyApproval != null ? requiresEmergencyApproval : false);
        newQueue.setAutoApproveEmergency(autoApproveEmergency != null ? autoApproveEmergency : false);
        assignNewQueueQrCode(newQueue);

        Queue savedQueue = queueRepository.save(newQueue); // save first

        Map<String, Object> details = new HashMap<>();
        details.put("queueId", savedQueue.getId());
        details.put("placeId", placeId);
        details.put("serviceId", serviceId);
        auditLogService.logEvent("QUEUE_CREATED",
                "Queue created for service: " + serviceName,
                details);

        return savedQueue;
    }

    public Queue createNewQueue(String providerId, String serviceName, String placeId, String serviceId,
                                Integer maxCapacity, Boolean supportsGroupToken, Boolean emergencySupport, Integer emergencyPriorityWeight) {
        log.info("Creating queue with advanced settings for providerId={}", providerId);

        User provider = userRepository.findById(providerId)
                .orElseThrow(() -> new RuntimeException("Provider not found"));

        Place place = placeService.getPlaceById(placeId);
        if (place == null) {
            throw new RuntimeException("Place not found");
        }

        if (!catalogAccessService.canRunQueueAt(provider, place)) {
            throw new com.qflow.backend.exception.AccessDeniedException("Provider does not have access to this place");
        }

        Service service = serviceService.getServiceById(serviceId);
        if (service == null) {
            throw new RuntimeException("Service not found");
        }

        if (!service.getPlaceId().equals(placeId)) {
            throw new RuntimeException("Service does not belong to the selected place");
        }

        Queue newQueue = new Queue(providerId, serviceName, placeId, serviceId);
        newQueue.setMaxCapacity(maxCapacity);
        newQueue.setSupportsGroupToken(supportsGroupToken != null ? supportsGroupToken : false);
        newQueue.setEmergencySupport(emergencySupport != null ? emergencySupport : false);
        newQueue.setEmergencyPriorityWeight(emergencyPriorityWeight != null ? emergencyPriorityWeight : 10);
        assignNewQueueQrCode(newQueue);

        return queueRepository.save(newQueue);
    }

    public List<Queue> getQueuesByProviderId(String providerId) {
        log.info("Fetching queues for providerId={}", providerId);
        List<Queue> queues = queueRepository.findByProviderId(providerId);
        queues = queues.stream()
                .filter(queue -> queue.getProviderId().equals(providerId))
                .collect(Collectors.toList());
        log.debug("Filtered to {} queues for providerId={}", queues.size(), providerId);
        return queues;
    }

    @Cacheable(value = "queuesByPlace", key = "#placeId")
    public List<Queue> getQueuesByPlaceId(String placeId) {
        log.info("Fetching queues for placeId={}", placeId);
        return queueRepository.findByPlaceId(placeId);
    }

    public List<Queue> getQueuesByServiceId(String serviceId) {
        log.info("Fetching queues for serviceId={}", serviceId);
        return queueRepository.findByServiceId(serviceId);
    }

    @Cacheable(value = "queues", key = "#queueId")
    public Queue getQueueById(String queueId) {
        return getQueueOrThrow(queueId);
    }

    public List<Queue> getAllQueues() {
        log.info("Fetching all active queues");
        return queueRepository.findByIsActive(true);
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue completeToken(String queueId, String tokenId) {
        Queue queue = getQueueOrThrow(queueId);

        QueueToken token = queue.getTokens().stream()
                .filter(t -> t.getTokenId().equals(tokenId))
                .findFirst()
                .orElseThrow(() -> {
                    log.error("Token not found: {}", tokenId);
                    return new ResourceNotFoundException("Token not found with id " + tokenId);
                });

        token.setStatus(TokenStatus.COMPLETED.toString());
        token.setCompletedAt(LocalDateTime.now());

        if (token.getServedAt() != null) {
            long durationInMinutes = java.time.Duration.between(token.getServedAt(), token.getCompletedAt()).toMinutes();
            token.setServiceDurationMinutes(durationInMinutes);
        }

        clearUserActiveTokenIfRegistered(token.getUserId());

        Place place = safeGetPlace(queue.getPlaceId());
        sendTokenCompletedNotifications(queue, place, token);
        notifyNextInLineIfNeeded(queue, place);

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.info("Token {} marked COMPLETED", tokenId);

        Map<String, Object> details = new HashMap<>();
        details.put("queueId", queueId);
        details.put("tokenId", tokenId);
        auditLogService.logEvent("TOKEN_COMPLETED", "Token completed", details);
        return updatedQueue;
    }

    @Scheduled(fixedRate = 3600000) // Run every hour
    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public void cleanupExpiredTokens() {
        log.info("Cleaning up expired tokens (older than 24 hours)...");
        List<Queue> allQueues = queueRepository.findAll();

        for (Queue queue : allQueues) {
            boolean modified = false;
            Iterator<QueueToken> iterator = queue.getTokens().iterator();

            while (iterator.hasNext()) {
                QueueToken token = iterator.next();
                if (token.getIssuedAt().isBefore(LocalDateTime.now().minusHours(24))) {
                    userRepository.findById(token.getUserId()).ifPresent(user -> {
                        if (token.getTokenId().equals(user.getActiveTokenId())) {
                            user.setActiveTokenId(null);
                            user.setLastQueueJoinTime(null);
                            userRepository.save(user);
                        }
                    });
                    iterator.remove();
                    modified = true;
                    log.info("Removed expired token: {}", token.getTokenId());
                }
            }

            if (modified) {
                queueRepository.save(queue);
                broadcastQueueUpdate(queue.getId(), queue);
            }
        }
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue cancelToken(String queueId, String tokenId, String reason) {
        Queue queue = getQueueOrThrow(queueId);

        // First check in regular tokens
        Optional<QueueToken> tokenOpt = queue.getTokens().stream()
                .filter(t -> t.getTokenId().equals(tokenId))
                .findFirst();

        if (tokenOpt.isPresent()) {
            QueueToken token = tokenOpt.get();
            token.setStatus(TokenStatus.CANCELLED.toString());
            token.setCancellationReason(reason);
            token.setCompletedAt(LocalDateTime.now());

            // Clear user's active token if registered (skip guest/walk-in tokens)
            clearUserActiveTokenIfRegistered(token.getUserId());

            // Notify user if registered
            notifyUserIfRegistered(
                    token.getUserId(),
                    "/queue/token-cancelled",
                    Map.of(
                            "tokenId", tokenId,
                            "queueId", queueId,
                            "reason", reason != null ? reason : "Your token was cancelled by the provider."
                    )
            );
        } else {
            // Check pending emergency tokens
            boolean removed = queue.getPendingEmergencyTokens().removeIf(t -> t.getTokenId().equals(tokenId));
            if (!removed) {
                log.error("Token not found for cancellation: {}", tokenId);
                throw new ResourceNotFoundException("Token not found with id " + tokenId);
            }
            // For pending tokens, no user state to clear (they never became active)
        }

        notifyNextInLineIfNeeded(queue, safeGetPlace(queue.getPlaceId()));
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);
        log.info("Token {} cancelled", tokenId);

        // Fix: Use HashMap to allow null reason
        Map<String, Object> details = new HashMap<>();
        details.put("queueId", queueId);
        details.put("tokenId", tokenId);
        details.put("reason", reason); // reason may be null
        auditLogService.logEvent("TOKEN_CANCELLED",
                "Token cancelled" + (reason != null ? ": " + reason : ""),
                details);

        return updatedQueue;
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true)
    public Queue reorderQueue(String queueId, List<QueueToken> newTokens) {
        Queue queue = getQueueOrThrow(queueId);
        queue.setTokens(newTokens);
        newTokens.stream()
                .filter(t -> "WAITING".equals(t.getStatus()))
                .forEach(t -> {
                    t.setNotificationSent(false);
                    t.setNextTurnNotified(false);
                });
        notifyNextInLineIfNeeded(queue, safeGetPlace(queue.getPlaceId()));
        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.info("Queue reordered for queueId={}", queueId);
        return updatedQueue;
    }

    @PostConstruct
    public void cleanupInconsistentTokenStatuses() {
        log.info("Cleaning up inconsistent token statuses...");
        List<Queue> allQueues = queueRepository.findAll();

        for (Queue queue : allQueues) {
            boolean needsUpdate = false;

            long inServiceCount = queue.getTokens().stream()
                    .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus()))
                    .count();

            if (inServiceCount > 1) {
                log.warn("Queue {} has {} IN_SERVICE tokens, fixing...", queue.getId(), inServiceCount);

                boolean foundFirst = false;
                for (QueueToken token : queue.getTokens()) {
                    if (TokenStatus.IN_SERVICE.toString().equals(token.getStatus())) {
                        if (!foundFirst) {
                            foundFirst = true;
                        } else {


                            token.setStatus(TokenStatus.COMPLETED.toString());
                            needsUpdate = true;
                        }
                    }
                }
            }

            if (needsUpdate) {
                queueRepository.save(queue);
                log.info("Fixed inconsistent token statuses for queue {}", queue.getId());
            }
        }
    }

    @CacheEvict(value = {"queues", "queuesByPlace"}, allEntries = true) // <-- added
    public Queue updateQueueStatistics(String queueId) {
        Queue queue = getQueueOrThrow(queueId);

        if (queue.getStatistics() == null) {
            queue.setStatistics(new Queue.QueueStatistics());
        }

        queue.getStatistics().setTotalServed(
                (int) queue.getTokens().stream()
                        .filter(t -> TokenStatus.COMPLETED.toString().equals(t.getStatus()))
                        .count()
        );

        Queue updatedQueue = queueRepository.save(queue);
        broadcastQueueUpdate(queueId, updatedQueue);

        log.info("Updated statistics for queue {}", queueId);
        return updatedQueue;
    }

    public List<Queue> getQueuesByUserId(String userId) {
        return queueRepository.findAll().stream()
                .filter(queue -> queue.getTokens().stream()
                        .anyMatch(token -> Objects.equals(token.getUserId(), userId)))
                .collect(Collectors.toList());
    }

    public Integer calculateCurrentWaitTime(String queueId) {
        Queue queue = getQueueOrThrow(queueId);

        if (queue.getTokens() == null || queue.getTokens().isEmpty()) {
            return 0;
        }

        long waitingTokens = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                .count();

        Service service = serviceService.getServiceById(queue.getServiceId());
        Integer averageServiceTime = service != null ? service.getAverageServiceTime() : 5;

        return (int) (waitingTokens * averageServiceTime);
    }

    public Map<String, Object> getBestTimeToJoin(String queueId) {
        LocalDateTime thirtyDaysAgo = LocalDateTime.now().minusDays(30);
        List<QueueHourlyStats> stats = statsRepository.findByQueueIdAndHourBetween(queueId, thirtyDaysAgo, LocalDateTime.now());

        Map<Integer, Double> avgByHour = stats.stream()
                .collect(Collectors.groupingBy(
                        s -> s.getHour().getHour(),
                        Collectors.averagingInt(QueueHourlyStats::getWaitingCount)
                ));

        List<Map.Entry<Integer, Double>> sorted = avgByHour.entrySet().stream()
                .sorted(Map.Entry.comparingByValue())
                .limit(3)
                .collect(Collectors.toList());

        List<String> bestHours = sorted.stream()
                .map(e -> String.format("%02d:00 - %02d:00", e.getKey(), (e.getKey() + 1) % 24))
                .collect(Collectors.toList());

        List<Double> averages = sorted.stream()
                .map(Map.Entry::getValue)
                .collect(Collectors.toList());

        return Map.of(
                "bestHours", bestHours,
                "averageWaitTimes", averages
        );
    }

    public QueueToken addTokenByType(String queueId, String userId, String tokenType) {
        if ("GROUP".equalsIgnoreCase(tokenType)) {
            throw new UnsupportedOperationException("Group tokens cannot be joined via QR");
        } else if ("EMERGENCY".equalsIgnoreCase(tokenType)) {
            return addEmergencyToken(queueId, userId, "Joined via QR");
        } else {
            return addNewToken(queueId, userId);
        }
    }

    // In QueueService.java

    public UserPositionDTO getUserPosition(String queueId, String userId) {
        Queue queue = getQueueOrThrow(queueId);

        // Find token belonging to user
        QueueToken userToken = queue.getTokens().stream()
                .filter(t -> Objects.equals(t.getUserId(), userId))
                .findFirst()
                .orElse(null);

        if (userToken == null) {
            return new UserPositionDTO(queueId, userId, null, null, null, queue.getEstimatedWaitTime());
        }

        // Compute position among waiting tokens (only WAITING tokens count)
        List<QueueToken> waitingTokens = queue.getTokens().stream()
                .filter(t -> TokenStatus.WAITING.toString().equals(t.getStatus()))
                .sorted((t1, t2) -> {
                    // Priority first, then issue time
                    if (!t1.getPriority().equals(t2.getPriority())) {
                        return t2.getPriority() - t1.getPriority();
                    }
                    return t1.getIssuedAt().compareTo(t2.getIssuedAt());
                })
                .collect(Collectors.toList());

        int position = -1;
        for (int i = 0; i < waitingTokens.size(); i++) {
            if (waitingTokens.get(i).getTokenId().equals(userToken.getTokenId())) {
                position = i + 1; // 1‑based
                break;
            }
        }

        return new UserPositionDTO(
                queueId,
                userId,
                userToken.getTokenId(),
                position > 0 ? position : null,
                userToken.getStatus(),
                queue.getEstimatedWaitTime()
        );
    }
}