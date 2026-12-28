package com.qflow.backend.service;

import com.qflow.backend.dto.*;
import com.qflow.backend.enums.Role;
import com.qflow.backend.enums.TokenStatus;
import com.qflow.backend.exception.QueueInactiveException;
import com.qflow.backend.exception.ResourceNotFoundException;
import com.qflow.backend.exception.UserAlreadyInQueueException;
import com.qflow.backend.model.*;
import com.qflow.backend.model.Queue;
import com.qflow.backend.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.time.LocalDateTime;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.qflow.backend.exception.AccessDeniedException;
import com.qflow.backend.model.*;
import com.qflow.backend.model.Queue;

@ExtendWith(MockitoExtension.class)
class QueueServiceTest {

    @Mock
    private QueueRepository queueRepository;

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @Mock
    private UserRepository userRepository;

    @Mock
    private PlaceService placeService;

    @Mock
    private ServiceService serviceService;

    @Mock
    private FeedbackService feedbackService;

    @Mock
    private FeedbackRepository feedbackRepository;

    @Mock
    private QueueHourlyStatsRepository statsRepository;

    @Mock
    private ExportService exportService;

    @Mock
    private ExportCacheService exportCacheService;

    @Mock
    private AuditLogService auditLogService;

    @Mock
    private NotificationPreferenceRepository notificationPreferenceRepository;

    @Mock
    private QRCodeService qrCodeService;

    @Mock
    private EmailService emailService;

    @Mock
    private SmsService smsService;

    @Mock
    private CatalogAccessService catalogAccessService;

    @InjectMocks
    private QueueService queueService;

    private Queue testQueue;
    private User testUser;
    private final String queueId = "queue123";
    private final String userId = "user123";
    private final String providerId = "provider123";
    private final String placeId = "place123";
    private final String serviceId = "service123";

    @BeforeEach
    void setUp() {
        testQueue = new Queue(providerId, "Test Service", placeId, serviceId);
        testQueue.setId(queueId);
        testQueue.setIsActive(true);
        testQueue.setMaxCapacity(10);
        testQueue.setSupportsGroupToken(true);
        testQueue.setEmergencySupport(true);
        testQueue.setAutoApproveEmergency(false);
        testQueue.setEmergencyPriorityWeight(10);
        testQueue.setTokens(new ArrayList<>());
        testQueue.setPendingEmergencyTokens(new ArrayList<>());
        testQueue.setTokenCounter(0);

        testUser = User.builder()
                .id(userId)
                .name("Test User")
                .email("test@example.com")
                .role(Role.USER)
                .activeTokenId(null)
                .lastQueueJoinTime(null)
                .build();
    }

    private QueueToken createTestToken(String tokenId, String status) {
        return new QueueToken(tokenId, userId, testUser.getName(), status, LocalDateTime.now());
    }

    // ================= ADD NEW TOKEN =================

    @Test
    void addNewTokenSuccess() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addNewToken(queueId, userId);

        assertNotNull(token);
        assertEquals("queue123-T-001", token.getTokenId());

        verify(queueRepository).findById(queueId);
        // Updated to times(2) because getUserOrThrow is called twice in the current logic
        verify(userRepository, times(2)).findById(userId);
        verify(userRepository).save(any(User.class));
        verify(queueRepository).save(any(Queue.class));
    }

    @Test
    void addNewTokenQueueInactive() {
        testQueue.setIsActive(false);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(QueueInactiveException.class, () -> queueService.addNewToken(queueId, userId));
        verify(queueRepository, never()).save(any());
    }

    @Test
    void addNewTokenUserAlreadyHasActiveToken() {
        testUser.setActiveTokenId("T-001");
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));

        assertThrows(UserAlreadyInQueueException.class, () -> queueService.addNewToken(queueId, userId));
        verify(queueRepository, never()).save(any());
    }

    @Test
    void addNewTokenUserAlreadyInThisQueue() {
        QueueToken existingToken = createTestToken("T-001", TokenStatus.WAITING.toString());
        testQueue.getTokens().add(existingToken);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));

        assertThrows(UserAlreadyInQueueException.class, () -> queueService.addNewToken(queueId, userId));
        verify(queueRepository, never()).save(any());
    }

    @Test
    void addNewTokenQueueFull() {
        for (int i = 0; i < 10; i++) {
            testQueue.getTokens().add(new QueueToken("T-" + i, "otherUser" + i, "Other",
                    TokenStatus.WAITING.toString(), LocalDateTime.now()));
        }

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));

        assertThrows(com.qflow.backend.exception.QueueFullException.class,
                () -> queueService.addNewToken(queueId, userId));

        verify(queueRepository, never()).save(any());
    }

    // ================= ADD NEW TOKEN WITH DETAILS =================

    @Test
    void addNewTokenWithDetailsSuccess() {
        TokenRequestDTO details = new TokenRequestDTO();
        details.setPurpose("Consultation");
        details.setCondition("Fever");
        details.setNotes("Bring ID");
        details.setIsPrivate(false);
        details.setVisibleToProvider(true);
        details.setVisibleToAdmin(true);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addNewTokenWithDetails(queueId, userId, details);

        assertNotNull(token);
        assertEquals("queue123-T-001", token.getTokenId());
        assertEquals(TokenStatus.WAITING.toString(), token.getStatus());
        assertNotNull(token.getUserDetails());
        assertEquals("Consultation", token.getUserDetails().getPurpose());
        assertEquals("Fever", token.getUserDetails().getCondition());
        assertEquals("Bring ID", token.getUserDetails().getNotes());
        assertFalse(token.getUserDetails().getIsPrivate());

        verify(userRepository).save(argThat(user -> user.getActiveTokenId().equals(token.getTokenId())));
    }

    // ================= ADD GROUP TOKEN =================

    @Test
    void addGroupTokenSuccess() {
        List<QueueToken.GroupMember> members = List.of(
                new QueueToken.GroupMember("Member1", "Details1"),
                new QueueToken.GroupMember("Member2", "Details2")
        );

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addGroupToken(queueId, userId, members);

        assertNotNull(token);
        assertEquals("queue123-G-001", token.getTokenId());
        assertTrue(token.getIsGroup());
        assertEquals(2, token.getGroupSize());
        assertEquals(members, token.getGroupMembers());
        verify(userRepository).save(argThat(user -> user.getActiveTokenId().equals(token.getTokenId())));
    }

    @Test
    void addGroupTokenQueueDoesNotSupportGroup() {
        testQueue.setSupportsGroupToken(false);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(UnsupportedOperationException.class,
                () -> queueService.addGroupToken(queueId, userId, List.of()));
    }

    @Test
    void addGroupTokenInsufficientMembers() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(IllegalArgumentException.class,
                () -> queueService.addGroupToken(queueId, userId, List.of()));
    }

    // ================= ADD EMERGENCY TOKEN =================

    @Test
    void addEmergencyTokenAutoApproved() {
        testQueue.setAutoApproveEmergency(true);
        String emergencyDetails = "Severe pain";

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addEmergencyToken(queueId, userId, emergencyDetails);

        assertNotNull(token);
        assertEquals("queue123-E-001", token.getTokenId());
        assertTrue(token.getIsEmergency());
        assertEquals(emergencyDetails, token.getEmergencyDetails());
        assertEquals(10, token.getPriority());
        assertEquals(TokenStatus.WAITING.toString(), token.getStatus());
        verify(userRepository).save(argThat(user -> user.getActiveTokenId().equals(token.getTokenId())));
    }

    @Test
    void addEmergencyTokenPendingApproval() {
        String emergencyDetails = "Severe pain";

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addEmergencyToken(queueId, userId, emergencyDetails);

        assertNotNull(token);
        assertEquals("queue123-E-001", token.getTokenId());
        assertEquals(TokenStatus.PENDING.toString(), token.getStatus());
        assertEquals(1, testQueue.getPendingEmergencyTokens().size());
        verify(userRepository, never()).save(any()); // user not activated yet
    }

    @Test
    void addEmergencyTokenQueueDoesNotSupportEmergency() {
        testQueue.setEmergencySupport(false);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(UnsupportedOperationException.class,
                () -> queueService.addEmergencyToken(queueId, userId, "details"));
    }

    // ================= APPROVE EMERGENCY TOKEN =================

    @Test
    void approveEmergencyTokenSuccess() {
        QueueToken pending = new QueueToken("E-001", userId, testUser.getName(), TokenStatus.PENDING.toString(),
                LocalDateTime.now(), "Emergency", 10);
        testQueue.getPendingEmergencyTokens().add(pending);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.approveEmergencyToken(queueId, "E-001", true, null);

        assertTrue(updated.getPendingEmergencyTokens().isEmpty());
        Optional<QueueToken> approved = updated.getTokens().stream()
                .filter(t -> t.getTokenId().equals("E-001")).findFirst();
        assertTrue(approved.isPresent());
        assertEquals(TokenStatus.WAITING.toString(), approved.get().getStatus());
        verify(userRepository).save(argThat(user -> user.getActiveTokenId().equals("E-001")));
        verify(messagingTemplate).convertAndSendToUser(eq(userId), eq("/queue/emergency-approved"), any(Map.class));
    }

    @Test
    void approveEmergencyTokenReject() {
        QueueToken pending = new QueueToken("E-001", userId, testUser.getName(), TokenStatus.PENDING.toString(),
                LocalDateTime.now(), "Emergency", 10);
        testQueue.getPendingEmergencyTokens().add(pending);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.approveEmergencyToken(queueId, "E-001", false, "No staff available");

        assertTrue(updated.getPendingEmergencyTokens().isEmpty());
        assertTrue(updated.getTokens().stream().noneMatch(t -> t.getTokenId().equals("E-001")));
        verify(userRepository, never()).save(any());
        verify(messagingTemplate).convertAndSendToUser(eq(userId), eq("/queue/emergency-approved"), any(Map.class));
    }

    @Test
    void approveEmergencyTokenNotFound() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(ResourceNotFoundException.class,
                () -> queueService.approveEmergencyToken(queueId, "E-001", true, null));
    }

    // ================= GET PENDING EMERGENCY TOKENS =================

    @Test
    void getPendingEmergencyTokensSuccess() {
        QueueToken pending = new QueueToken("E-001", userId, testUser.getName(), TokenStatus.PENDING.toString(),
                LocalDateTime.now(), "Emergency", 10);
        testQueue.getPendingEmergencyTokens().add(pending);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        List<QueueToken> result = queueService.getPendingEmergencyTokens(queueId);

        assertEquals(1, result.size());
        assertEquals("E-001", result.get(0).getTokenId());
    }

    // ================= SERVE NEXT TOKEN =================

    @Test
    void serveNextTokenWithNoInServiceToken() {
        List<QueueToken> waiting = Arrays.asList(
                createTestToken("T-001", TokenStatus.WAITING.toString()),
                createTestToken("T-002", TokenStatus.WAITING.toString())
        );
        testQueue.setTokens(waiting);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.serveNextToken(queueId);

        Optional<QueueToken> inService = updated.getTokens().stream()
                .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus())).findFirst();
        assertTrue(inService.isPresent());
        assertEquals("T-001", inService.get().getTokenId());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

    @Test
    void serveNextTokenWithExistingInServiceToken() {
        QueueToken inService = createTestToken("T-001", TokenStatus.IN_SERVICE.toString());
        QueueToken waiting = createTestToken("T-002", TokenStatus.WAITING.toString());
        testQueue.setTokens(Arrays.asList(inService, waiting));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        // The method will call getUserOrThrow for the user of the in-service token (userId)
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.serveNextToken(queueId);

        // Previous in-service should be completed
        Optional<QueueToken> completed = updated.getTokens().stream()
                .filter(t -> TokenStatus.COMPLETED.toString().equals(t.getStatus()) &&
                        t.getTokenId().equals("T-001")).findFirst();
        assertTrue(completed.isPresent());

        // New token should be in service
        Optional<QueueToken> newInService = updated.getTokens().stream()
                .filter(t -> TokenStatus.IN_SERVICE.toString().equals(t.getStatus()) &&
                        t.getTokenId().equals("T-002")).findFirst();
        assertTrue(newInService.isPresent());

        // Verify user's active token was cleared for the completed token
        verify(userRepository).save(argThat(user -> user.getActiveTokenId() == null));
    }

    @Test
    void serveNextTokenNoWaitingTokens() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        Queue updated = queueService.serveNextToken(queueId);

        assertSame(testQueue, updated);
        verify(queueRepository, never()).save(any());
    }

    // ================= COMPLETE TOKEN =================

    @Test
    void completeTokenSuccess() {
        QueueToken token = createTestToken("T-001", TokenStatus.IN_SERVICE.toString());
        token.setServedAt(LocalDateTime.now().minusMinutes(5));
        testQueue.getTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.completeToken(queueId, "T-001");

        Optional<QueueToken> completed = updated.getTokens().stream()
                .filter(t -> t.getTokenId().equals("T-001")).findFirst();
        assertTrue(completed.isPresent());
        assertEquals(TokenStatus.COMPLETED.toString(), completed.get().getStatus());
        assertNotNull(completed.get().getCompletedAt());
        assertNotNull(completed.get().getServiceDurationMinutes());
        verify(userRepository).save(argThat(user -> user.getActiveTokenId() == null));
    }

    @Test
    void completeTokenNotFound() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(ResourceNotFoundException.class,
                () -> queueService.completeToken(queueId, "T-001"));
    }

    // ================= CANCEL TOKEN =================






    // ================= REORDER QUEUE =================

    @Test
    void reorderQueueSuccess() {
        List<QueueToken> oldTokens = Arrays.asList(
                createTestToken("T-001", TokenStatus.WAITING.toString()),
                createTestToken("T-002", TokenStatus.WAITING.toString())
        );
        testQueue.setTokens(oldTokens);

        List<QueueToken> newOrder = Arrays.asList(oldTokens.get(1), oldTokens.get(0));
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.reorderQueue(queueId, newOrder);

        assertEquals(newOrder, updated.getTokens());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

    // ================= RESET QUEUE WITH OPTIONS =================

    @Test
    void resetQueueWithOptionsSuccessWithoutPreserve() {
        QueueResetRequestDTO request = new QueueResetRequestDTO();
        request.setPreserveData(false);

        testQueue.getTokens().add(createTestToken("T-001", TokenStatus.WAITING.toString()));
        testQueue.getTokens().add(createTestToken("T-002", TokenStatus.WAITING.toString()));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).role(Role.PROVIDER).build()));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueResetResponseDTO response = queueService.resetQueueWithOptions(queueId, request, providerId);

        assertTrue(response.getSuccess());
        assertEquals(2, response.getTokensReset());
        assertNull(response.getExportFileUrl());
        verify(queueRepository).save(argThat(queue -> queue.getTokens().isEmpty()));
        verify(notificationPreferenceRepository).deleteByQueueId(queueId);
    }

    // ================= CANCEL TOKEN =================

    @Test
    void cancelTokenFromWaitingSuccess() {
        // Arrange
        String reason = "Provider requested cancellation";
        QueueToken token = createTestToken("T-001", TokenStatus.WAITING.toString());
        testUser.setActiveTokenId("T-001");
        testQueue.getTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        // Act
        Queue updated = queueService.cancelToken(queueId, "T-001", reason);

        // Assert – token should still exist with status CANCELLED
        Optional<QueueToken> cancelledToken = updated.getTokens().stream()
                .filter(t -> t.getTokenId().equals("T-001"))
                .findFirst();
        assertTrue(cancelledToken.isPresent());
        assertEquals(TokenStatus.CANCELLED.toString(), cancelledToken.get().getStatus());
        assertEquals(reason, cancelledToken.get().getCancellationReason());

        // Verify User state was cleared
        verify(userRepository).save(argThat(user -> user.getActiveTokenId() == null));

        // Verify WebSocket notification was sent
        verify(messagingTemplate).convertAndSendToUser(
                eq(userId),
                eq("/queue/token-cancelled"),
                argThat(map -> ((Map)map).get("reason").equals(reason))
        );
    }

    @Test
    void cancelTokenFromPendingEmergencySuccess() {
        // Arrange
        String reason = "Emergency not valid";
        QueueToken token = new QueueToken(
                "E-001",
                userId,
                testUser.getName(),
                TokenStatus.PENDING.toString(),
                LocalDateTime.now(),
                "Emergency",
                10
        );

        testQueue.getPendingEmergencyTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        // Act
        Queue updated = queueService.cancelToken(queueId, "E-001", reason);

        // Assert
        assertTrue(updated.getPendingEmergencyTokens().isEmpty());

        // ❗ No notification should be sent for pending tokens
        verify(messagingTemplate, never()).convertAndSendToUser(
                anyString(),
                eq("/queue/token-cancelled"),
                anyMap()
        );
    }

    @Test
    void cancelTokenNotFound() {
        // Arrange
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        // Act & Assert
        // Added the reason parameter to match method signature
        assertThrows(ResourceNotFoundException.class,
                () -> queueService.cancelToken(queueId, "T-001", "Random Reason"));
    }

    @Test
    void resetQueueWithOptionsSuccessWithPreserve() throws Exception {
        QueueResetRequestDTO request = new QueueResetRequestDTO();
        request.setPreserveData(true);
        request.setReportType("full");
        request.setIncludeUserDetails(true);

        testQueue.getTokens().add(createTestToken("T-001", TokenStatus.WAITING.toString()));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).role(Role.PROVIDER).build()));
        when(exportService.exportQueueToPdf(eq(testQueue), eq("full"), eq(true))).thenReturn(new byte[]{1,2,3});
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueResetResponseDTO response = queueService.resetQueueWithOptions(queueId, request, providerId);
        verify(notificationPreferenceRepository).deleteByQueueId(queueId);

        assertTrue(response.getSuccess());
        assertEquals(1, response.getTokensReset());
        assertNotNull(response.getExportFileUrl());
        verify(exportCacheService).saveExport(anyString(), any(byte[].class), anyString(), eq(queueId), eq("full"), eq("pdf"));
    }

    @Test
    void resetQueueWithOptionsAccessDenied() {
        QueueResetRequestDTO request = new QueueResetRequestDTO();
        request.setPreserveData(false);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById("otherUser")).thenReturn(Optional.of(User.builder().id("otherUser").role(Role.USER).build()));

        assertThrows(AccessDeniedException.class,
                () -> queueService.resetQueueWithOptions(queueId, request, "otherUser"));
    }

// ================= GET USER DETAILS FOR TOKEN =================

    @Test
    void getUserDetailsForTokenAsOwner() {
        QueueToken token = createTestToken("T-001", TokenStatus.WAITING.toString());
        UserQueueDetails details = new UserQueueDetails();
        details.setPurpose("Test");
        details.setCondition("None");
        details.setNotes("Note");
        details.setIsPrivate(false);
        token.setUserDetails(details);
        testQueue.getTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(userId)).thenReturn(Optional.of(testUser));

        UserDetailsResponseDTO response = queueService.getUserDetailsForToken(queueId, "T-001", userId, Role.USER);

        assertTrue(response.getDetailsVisible());
        assertEquals(userId, response.getUserId());
        assertEquals(testUser.getName(), response.getUserName());
        assertEquals("Test", response.getPurpose());
        assertEquals("None", response.getCondition());
        assertEquals("Note", response.getNotes());
    }

    @Test
    void getUserDetailsForTokenAsProvider() {
        QueueToken token = createTestToken("T-001", TokenStatus.WAITING.toString());
        UserQueueDetails details = new UserQueueDetails();
        details.setPurpose("Test");
        details.setVisibleToProvider(true);
        token.setUserDetails(details);
        testQueue.getTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).role(Role.PROVIDER).build()));

        UserDetailsResponseDTO response = queueService.getUserDetailsForToken(queueId, "T-001", providerId, Role.PROVIDER);

        assertTrue(response.getDetailsVisible());
        assertEquals("Test", response.getPurpose());
    }

    @Test
    void getUserDetailsForTokenPrivateNotVisible() {
        QueueToken token = createTestToken("T-001", TokenStatus.WAITING.toString());
        UserQueueDetails details = new UserQueueDetails();
        details.setPurpose("Test");
        details.setIsPrivate(true);
        token.setUserDetails(details);
        testQueue.getTokens().add(token);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).role(Role.PROVIDER).build()));

        UserDetailsResponseDTO response = queueService.getUserDetailsForToken(queueId, "T-001", providerId, Role.PROVIDER);

        assertTrue(response.getDetailsVisible()); // still visible because provider can see but private means fields hidden
        assertNull(response.getPurpose()); // purpose should be hidden
    }

    @Test
    void getUserDetailsForTokenNotFound() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(ResourceNotFoundException.class,
                () -> queueService.getUserDetailsForToken(queueId, "T-001", userId, Role.USER));
    }

// ================= CREATE NEW QUEUE =================
// ================= CREATE NEW QUEUE =================

    @Test
    void createNewQueueSimple() {
        // This method ONLY uses queueRepository, so we remove the other stubs
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue created = queueService.createNewQueue(providerId, "Test", placeId, serviceId);

        assertNotNull(created);
        assertEquals(providerId, created.getProviderId());
        assertEquals("Test", created.getServiceName());

        // Verify that the simple method didn't touch the services it didn't need
        verify(queueRepository).save(any(Queue.class));
        verifyNoInteractions(userRepository, placeService, serviceService);
    }

    @Test
    void createNewQueueWithAdvancedSettings() {
        // 1. Setup a Place with an adminId to avoid NPE
        Place place = new Place();
        place.setId(placeId);
        place.setAdminId("admin123");

        when(userRepository.findById(providerId)).thenReturn(Optional.of(
                User.builder()
                        .id(providerId)
                        .adminId("admin123")
                        .managedPlaceIds(List.of())
                        .build()
        ));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(catalogAccessService.canRunQueueAt(any(User.class), eq(place))).thenReturn(true);
        when(serviceService.getServiceById(serviceId)).thenReturn(
                Service.builder().placeId(placeId).build()
        );
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue created = queueService.createNewQueue(providerId, "Test", placeId, serviceId,
                20, true, true, 5, false, true);

        assertNotNull(created);
        assertEquals(20, created.getMaxCapacity());
        assertTrue(created.getSupportsGroupToken());
        assertTrue(created.getEmergencySupport());
        assertEquals(5, created.getEmergencyPriorityWeight());
        assertFalse(created.getRequiresEmergencyApproval());
        assertTrue(created.getAutoApproveEmergency());
    }
// ================= GET QUEUES BY PROVIDER =================

    @Test
    void getQueuesByProviderId() {
        List<Queue> queues = List.of(testQueue);
        when(queueRepository.findByProviderId(providerId)).thenReturn(queues);

        List<Queue> result = queueService.getQueuesByProviderId(providerId);

        assertEquals(1, result.size());
        verify(queueRepository).findByProviderId(providerId);
    }

// ================= GET QUEUES BY PLACE =================

    @Test
    void getQueuesByPlaceId() {
        List<Queue> queues = List.of(testQueue);
        when(queueRepository.findByPlaceId(placeId)).thenReturn(queues);

        List<Queue> result = queueService.getQueuesByPlaceId(placeId);

        assertEquals(1, result.size());
        verify(queueRepository).findByPlaceId(placeId);
    }

// ================= GET QUEUES BY SERVICE =================

    @Test
    void getQueuesByServiceId() {
        List<Queue> queues = List.of(testQueue);
        when(queueRepository.findByServiceId(serviceId)).thenReturn(queues);

        List<Queue> result = queueService.getQueuesByServiceId(serviceId);

        assertEquals(1, result.size());
        verify(queueRepository).findByServiceId(serviceId);
    }

// ================= SET QUEUE ACTIVE STATUS =================

    @Test
    void setQueueActiveStatus() {
        testQueue.setIsActive(false);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.setQueueActiveStatus(queueId, true);

        assertTrue(updated.getIsActive());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

// ================= UPDATE QUEUE STATISTICS =================

    @Test
    void updateQueueStatistics() {
        testQueue.getTokens().add(createTestToken("T-001", TokenStatus.COMPLETED.toString()));
        testQueue.getTokens().add(createTestToken("T-002", TokenStatus.WAITING.toString()));
        testQueue.setStatistics(new Queue.QueueStatistics());

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue updated = queueService.updateQueueStatistics(queueId);

        assertEquals(1, updated.getStatistics().getTotalServed());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

// ================= CALCULATE CURRENT WAIT TIME =================

    @Test
    void calculateCurrentWaitTime() {
        for (int i = 0; i < 5; i++) {
            testQueue.getTokens().add(createTestToken("T-00" + i, TokenStatus.WAITING.toString()));
        }
        Service service = new Service();
        service.setAverageServiceTime(3);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(serviceService.getServiceById(serviceId)).thenReturn(service);

        int waitTime = queueService.calculateCurrentWaitTime(queueId);

        assertEquals(15, waitTime); // 5 * 3
    }

    @Test
    void calculateCurrentWaitTimeNoService() {
        testQueue.getTokens().add(createTestToken("T-001", TokenStatus.WAITING.toString()));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(serviceService.getServiceById(serviceId)).thenReturn(null);

        int waitTime = queueService.calculateCurrentWaitTime(queueId);

        assertEquals(5, waitTime); // default 5
    }

// ================= GET BEST TIME TO JOIN =================

    @Test
    void getBestTimeToJoin() {
        LocalDateTime now = LocalDateTime.now();
        List<QueueHourlyStats> stats = List.of(
                createStat(now.withHour(9), 10),
                createStat(now.withHour(10), 5),
                createStat(now.withHour(11), 8)
        );
        when(statsRepository.findByQueueIdAndHourBetween(eq(queueId), any(), any())).thenReturn(stats);

        Map<String, Object> result = queueService.getBestTimeToJoin(queueId);

        assertTrue(result.containsKey("bestHours"));
        assertTrue(result.containsKey("averageWaitTimes"));
        List<String> bestHours = (List<String>) result.get("bestHours");
        assertEquals(3, bestHours.size());
        assertEquals("10:00 - 11:00", bestHours.get(0)); // lowest average (5)
    }

    private QueueHourlyStats createStat(LocalDateTime hour, int count) {
        QueueHourlyStats stat = new QueueHourlyStats();
        stat.setHour(hour);
        stat.setWaitingCount(count);
        return stat;
    }

    @Test
    void getUserPosition_UserInWaitingQueue_ReturnsCorrectPosition() {
        // Arrange
        QueueToken token1 = createTestToken("T-001", TokenStatus.WAITING.toString());
        QueueToken token2 = createTestToken("T-002", TokenStatus.WAITING.toString());
        token2.setUserId("user2");
        QueueToken token3 = createTestToken("T-003", TokenStatus.WAITING.toString());
        token3.setUserId("user3");

        testQueue.getTokens().addAll(List.of(token1, token2, token3));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        // Act
        UserPositionDTO position = queueService.getUserPosition(queueId, userId);

        // Assert
        assertEquals(1, position.getPosition());
        assertEquals("T-001", position.getTokenId());
    }

    @Test
    void getUserPosition_UserNotInQueue_ReturnsNullPosition() {
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        UserPositionDTO position = queueService.getUserPosition(queueId, "nonExistentUser");

        assertNull(position.getPosition());
        assertNull(position.getTokenId());
    }

    @Test
    void createNewQueueRejectedWhenProviderCannotRunQueuesAtPlace() {
        Place place = new Place();
        place.setId(placeId);
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).build()));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(catalogAccessService.canRunQueueAt(any(User.class), eq(place))).thenReturn(false);

        RuntimeException e = assertThrows(RuntimeException.class, () -> queueService.createNewQueue(providerId, "Test", placeId, serviceId,
                20, true, true, 5, false, true));
        assertEquals("Provider does not have access to this place", e.getMessage());
        verify(queueRepository, never()).save(any(Queue.class));
    }

    // ================= GUEST QR & MANUAL WALK-IN TOKENS =================

    @Test
    void addGuestTokenByPlaceQr_SuccessAndSetsTicketCode() {
        Place place = new Place();
        place.setId(placeId);
        place.setName("City Clinic");
        place.setQrToken("QRTOKEN123456789");
        place.setIsActive(true);
        place.setCreatedBy(providerId);

        testQueue.setPlaceId(placeId);
        testQueue.setIsActive(true);
        testQueue.setTokenCounter(0);

        GuestJoinQrRequest req = new GuestJoinQrRequest();
        req.setQueueId(queueId);
        req.setName("Rahul Patel");
        req.setPhone("9876543210");
        req.setEmail("rahul@example.com");

        when(placeService.getPlaceByQrToken("QRTOKEN123456789")).thenReturn(place);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).name("Dr. Shah").build()));

        GuestTokenResponse resp = queueService.addGuestTokenByPlaceQr("QRTOKEN123456789", req);

        assertEquals("T-001", resp.getShortTokenId());
        assertEquals("Rahul Patel", resp.getCustomerName());
        assertEquals("Dr. Shah", resp.getProviderName());
        assertEquals("WAITING", resp.getStatus());
        assertEquals(1, resp.getPosition());
        assertEquals("QR_GUEST", resp.getEntrySource());
        assertNotNull(resp.getTicketCode());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

    @Test
    void addGuestTokenByPlaceQr_DuplicatePhoneRejected() {
        Place place = new Place();
        place.setId(placeId);
        place.setIsActive(true);

        QueueToken existing = createTestToken(queueId + "-T-001", TokenStatus.WAITING.toString());
        existing.setIsGuest(true);
        existing.setGuestPhone("9876543210");
        existing.setGuestEmail("other@example.com");
        testQueue.setPlaceId(placeId);
        testQueue.getTokens().add(existing);

        GuestJoinQrRequest req = new GuestJoinQrRequest();
        req.setQueueId(queueId);
        req.setName("Rahul Patel");
        req.setPhone("9876543210");
        req.setEmail("rahul@example.com");

        when(placeService.getPlaceByQrToken("QRTOKEN123456789")).thenReturn(place);
        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));

        assertThrows(UserAlreadyInQueueException.class,
                () -> queueService.addGuestTokenByPlaceQr("QRTOKEN123456789", req));
    }

    @Test
    void addManualToken_WithoutPhoneOrEmail_Success() {
        testQueue.setIsActive(true);
        testQueue.setTokenCounter(2);

        ManualTokenRequest req = new ManualTokenRequest();
        req.setName("Senior Walk-in");

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        QueueToken token = queueService.addManualToken(queueId, req, providerId);

        assertEquals(queueId + "-T-003", token.getTokenId());
        assertEquals("Senior Walk-in", token.getUserName());
        assertTrue(token.getIsGuest());
        assertEquals("MANUAL", token.getEntrySource());
        assertNull(token.getGuestPhone());
        assertNull(token.getGuestEmail());
        verify(messagingTemplate).convertAndSend(eq("/topic/queues/" + queueId), any(Queue.class));
    }

    @Test
    void completeAndCancelGuestToken_DoNotRequireUserAccount() {
        QueueToken guest = new QueueToken(queueId + "-T-001", "GUEST-abc", "Walk-in", TokenStatus.IN_SERVICE.toString(), LocalDateTime.now());
        guest.setIsGuest(true);
        guest.setEntrySource("MANUAL");
        testQueue.getTokens().add(guest);

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue completed = queueService.completeToken(queueId, guest.getTokenId());
        assertEquals(TokenStatus.COMPLETED.toString(), completed.getTokens().get(0).getStatus());
        verify(userRepository, never()).findById("GUEST-abc");

        guest.setStatus(TokenStatus.WAITING.toString());
        Queue cancelled = queueService.cancelToken(queueId, guest.getTokenId(), "Left early");
        assertEquals(TokenStatus.CANCELLED.toString(), cancelled.getTokens().get(0).getStatus());
        verify(userRepository, never()).findById("GUEST-abc");
    }

    @Test
    void createNewQueueAutomaticallyGeneratesUniqueQrCode() {
        when(qrCodeService.generateUniqueQrToken()).thenReturn("QUEUEQRTOKEN1234");
        when(queueRepository.findByQrToken("QUEUEQRTOKEN1234")).thenReturn(Optional.empty());
        when(qrCodeService.generateQRCodeBase64("https://localhost:5173/join/queue/QUEUEQRTOKEN1234", 400, 400))
                .thenReturn("QUEUEQRBASE64");
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));

        Queue created = queueService.createNewQueue(providerId, "Dental Checkup", placeId, serviceId);

        assertEquals("QUEUEQRTOKEN1234", created.getQrToken());
        assertEquals("QUEUEQRBASE64", created.getQrCodeBase64());
        assertNotNull(created.getQrGeneratedAt());
        verify(qrCodeService).generateQRCodeBase64("https://localhost:5173/join/queue/QUEUEQRTOKEN1234", 400, 400);
    }

    @Test
    void addGuestTokenByQueueQr_JoinsDirectlyWithoutQueueId() {
        Place place = new Place();
        place.setId(placeId);
        place.setName("Dental Studio");
        place.setIsActive(true);

        testQueue.setPlaceId(placeId);
        testQueue.setQrToken("QUEUEQRTOKEN1234");
        testQueue.setIsActive(true);
        testQueue.setTokenCounter(0);

        GuestJoinQrRequest req = new GuestJoinQrRequest();
        req.setName("Meera Shah");
        req.setPhone("9898989898");
        req.setEmail("meera@example.com");

        when(queueRepository.findByQrToken("QUEUEQRTOKEN1234")).thenReturn(Optional.of(testQueue));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).name("Dr. Mehta").build()));

        GuestTokenResponse resp = queueService.addGuestTokenByQueueQr("QUEUEQRTOKEN1234", req);

        assertEquals("T-001", resp.getShortTokenId());
        assertEquals(queueId, resp.getQueueId());
        assertEquals("Meera Shah", resp.getCustomerName());
        assertEquals("Dr. Mehta", resp.getProviderName());
        assertEquals("QR_GUEST", resp.getEntrySource());
    }

    @Test
    void addGuestTokenByQueueQr_LoggedInUserLinksUserIdAndAllowsTicketCodeCancel() {
        Place place = new Place();
        place.setId(placeId);
        place.setName("Dental Studio");
        place.setIsActive(true);

        testQueue.setPlaceId(placeId);
        testQueue.setQrToken("QUEUEQRTOKEN5678");
        testQueue.setIsActive(true);
        testQueue.setTokenCounter(0);

        GuestJoinQrRequest req = new GuestJoinQrRequest();
        req.setName("Nensi Patel");
        req.setPhone("9876543210");
        req.setEmail("nensi@example.com");

        when(queueRepository.findByQrToken("QUEUEQRTOKEN5678")).thenReturn(Optional.of(testQueue));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).name("Dr. Mehta").build()));

        GuestTokenResponse resp = queueService.addGuestTokenByQueueQr("QUEUEQRTOKEN5678", req, "user-123");

        assertEquals(1, testQueue.getTokens().size());
        QueueToken saved = testQueue.getTokens().get(0);
        assertEquals("user-123", saved.getUserId());
        assertFalse(saved.getIsGuest());
        assertNotNull(resp.getTicketCode());

        // Duplicate active token for same logged-in user is rejected even with different phone/email
        GuestJoinQrRequest secondReq = new GuestJoinQrRequest();
        secondReq.setName("Nensi Patel");
        secondReq.setPhone("8765432109");
        secondReq.setEmail("other@example.com");
        assertThrows(UserAlreadyInQueueException.class,
                () -> queueService.addGuestTokenByQueueQr("QUEUEQRTOKEN5678", secondReq, "user-123"));

        // Ticket-code cancel still works for linked QR token
        GuestTokenResponse cancelled = queueService.cancelGuestTokenByQueueQr("QUEUEQRTOKEN5678", saved.getTokenId(), resp.getTicketCode());
        assertEquals("CANCELLED", cancelled.getStatus());
    }

    @Test
    void qrGuestJoinWhenQueueNotStartedAndNext_SendsBothGeneratedAndNextTurnEmailAndSms() {
        Place place = new Place();
        place.setId(placeId);
        place.setName("City Clinic");
        place.setIsActive(true);

        Service service = new Service();
        service.setId(serviceId);
        service.setAverageServiceTime(7);

        testQueue.setPlaceId(placeId);
        testQueue.setServiceId(serviceId);
        testQueue.setServiceName("OPD Queue");
        testQueue.setQrToken("QUEUEQR999");
        testQueue.setIsActive(true);
        testQueue.setTokenCounter(0);

        GuestJoinQrRequest req = new GuestJoinQrRequest();
        req.setName("Karan Patel");
        req.setPhone("9876543210");
        req.setEmail("karan@example.com");

        when(queueRepository.findByQrToken("QUEUEQR999")).thenReturn(Optional.of(testQueue));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(serviceService.getServiceById(serviceId)).thenReturn(service);
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).name("Dr. Shah").build()));

        queueService.addGuestTokenByQueueQr("QUEUEQR999", req);

        // Both emails sent: (1) Token Generated with "Queue has not started yet" + 7 min per token, AND (2) Next Turn!
        verify(emailService).sendTokenGeneratedEmail(
                eq("karan@example.com"), eq("Karan Patel"), eq("T-001"), eq("OPD Queue"),
                eq("City Clinic"), eq("Dr. Shah"), eq("Queue has not started yet"),
                eq(7), eq(1), eq(0), eq(0), contains("/join/queue/QUEUEQR999")
        );
        verify(emailService).sendNextTurnEmail(
                eq("karan@example.com"), eq("Karan Patel"), eq("T-001"), eq("OPD Queue"),
                eq("City Clinic"), eq("Dr. Shah"), eq("Queue has not started yet"),
                eq(7), contains("/join/queue/QUEUEQR999")
        );
        // Both SMS sent too!
        verify(smsService).sendTokenGeneratedSms(
                eq("9876543210"), eq("Karan Patel"), eq("T-001"), eq("OPD Queue"),
                eq("City Clinic"), eq("Queue has not started yet"), eq(7), eq(1),
                contains("/join/queue/QUEUEQR999")
        );
        verify(smsService).sendNextTurnSms(
                eq("9876543210"), eq("Karan Patel"), eq("T-001"), eq("OPD Queue"),
                eq("City Clinic"), eq("Queue has not started yet"), eq(7),
                contains("/join/queue/QUEUEQR999")
        );
    }

    @Test
    void serveNextAndCompleteSendThankYouAndNextTurnNotifications() {
        Place place = new Place();
        place.setId(placeId);
        place.setName("City Clinic");

        QueueToken t1 = new QueueToken(queueId + "-T-001", "GUEST-1", "First Guest", TokenStatus.IN_SERVICE.toString(), LocalDateTime.now().minusMinutes(5));
        t1.setIsGuest(true);
        t1.setGuestEmail("first@example.com");
        t1.setGuestPhone("9000000001");

        QueueToken t2 = new QueueToken(queueId + "-T-002", "GUEST-2", "Second Guest", TokenStatus.WAITING.toString(), LocalDateTime.now().minusMinutes(3));
        t2.setIsGuest(true);
        t2.setGuestEmail("second@example.com");
        t2.setGuestPhone("9000000002");
        t2.setNextTurnNotified(true); // already notified

        QueueToken t3 = new QueueToken(queueId + "-T-003", "GUEST-3", "Third Guest", TokenStatus.WAITING.toString(), LocalDateTime.now().minusMinutes(1));
        t3.setIsGuest(true);
        t3.setGuestEmail("third@example.com");
        t3.setGuestPhone("9000000003");

        testQueue.setPlaceId(placeId);
        testQueue.setServiceName("OPD Queue");
        testQueue.getTokens().addAll(List.of(t1, t2, t3));

        when(queueRepository.findById(queueId)).thenReturn(Optional.of(testQueue));
        when(placeService.getPlaceById(placeId)).thenReturn(place);
        when(queueRepository.save(any(Queue.class))).thenAnswer(inv -> inv.getArgument(0));
        when(userRepository.findById(providerId)).thenReturn(Optional.of(User.builder().id(providerId).name("Dr. Shah").build()));

        // Serving next auto-completes T-001 (Thank You!) -> moves T-002 to IN_SERVICE -> T-003 becomes NEXT (Next Turn alert!)
        queueService.serveNextToken(queueId);

        verify(emailService).sendTokenCompletedEmail(
                eq("first@example.com"), eq("First Guest"), eq("T-001"), eq("OPD Queue"),
                eq("City Clinic"), eq("Dr. Shah"), anyString(), anyString()
        );
        verify(smsService).sendTokenCompletedSms(
                eq("9000000001"), eq("First Guest"), eq("T-001"), eq("OPD Queue"), eq("City Clinic")
        );
        verify(emailService).sendNextTurnEmail(
                eq("third@example.com"), eq("Third Guest"), eq("T-003"), eq("OPD Queue"),
                eq("City Clinic"), eq("Dr. Shah"), eq("T-002"), eq(5), anyString()
        );
        verify(smsService).sendNextTurnSms(
                eq("9000000003"), eq("Third Guest"), eq("T-003"), eq("OPD Queue"),
                eq("City Clinic"), eq("T-002"), eq(5), anyString()
        );
    }
}
