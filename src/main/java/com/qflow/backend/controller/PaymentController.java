package com.qflow.backend.controller;

import com.qflow.backend.dto.OrderResponse;
import com.qflow.backend.dto.PayerDetails;
import com.qflow.backend.dto.TokenResponse;
import com.qflow.backend.enums.Role;
import com.qflow.backend.exception.AccessDeniedException;
import com.qflow.backend.model.Payment;
import com.qflow.backend.model.Token;
import com.qflow.backend.security.annotations.AdminOnly;
import com.qflow.backend.service.PaymentService;
import com.razorpay.Order;
import com.razorpay.RazorpayException;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.stream.Collectors;

@Slf4j
@RestController
@RequestMapping("/api/payment")
@RequiredArgsConstructor
@Tag(name = "Payments", description = "Endpoints for handling payments via Razorpay")
public class PaymentController {

    private final PaymentService paymentService;

    @PostMapping("/create-order")
    @Operation(summary = "Create a Razorpay order", description = "Creates an order for purchasing an admin or provider token.")
    @ApiResponse(responseCode = "200", description = "Order created",
            content = @Content(schema = @Schema(implementation = OrderResponse.class)))
    @ApiResponse(responseCode = "400", description = "Invalid token type")
    @ApiResponse(responseCode = "500", description = "Razorpay error")
    public OrderResponse createOrder(
            @Parameter(description = "Email of the user for whom the token is purchased") @RequestParam String email,
            @Parameter(description = "Role (ADMIN or PROVIDER)") @RequestParam Role role,
            @Parameter(description = "Token type: 1_MONTH, 1_YEAR, or LIFETIME") @RequestParam String tokenType,
            @Parameter(description = "Admin ID (PROVIDER tokens bought by an admin)") @RequestParam(required = false) String adminId,
            @Parameter(description = "Place the provider works at (PROVIDER tokens bought by the provider; links the token to that place and its admin)") @RequestParam(required = false) String placeId,
            @Parameter(description = "Payer's full name") @RequestParam(required = false) String payerName,
            @Parameter(description = "Payer's mobile number") @RequestParam(required = false) String payerPhone,
            @Parameter(description = "Payer's UPI ID, e.g. name@okaxis (required when preferredMethod=upi)") @RequestParam(required = false) String upiId,
            @Parameter(description = "Preferred method: upi, card, netbanking or wallet") @RequestParam(required = false) String preferredMethod,
            Authentication authentication
    ) throws Exception {
        String cleanAdminId = adminId != null && !adminId.isBlank() ? adminId.trim() : null;
        if (cleanAdminId != null) {
            boolean isSameAdmin = authentication != null
                    && authentication.isAuthenticated()
                    && cleanAdminId.equals(authentication.getName())
                    && authentication.getAuthorities().stream()
                    .anyMatch(a -> "ROLE_ADMIN".equals(a.getAuthority()));
            if (!isSameAdmin) {
                throw new AccessDeniedException("Only the signed-in admin can purchase a team provider token");
            }
        }
        log.info("createOrder request: email={}, role={}, tokenType={}, adminId={}, method={}", email, role, tokenType, cleanAdminId, preferredMethod);
        PayerDetails payer = PayerDetails.of(payerName, payerPhone, upiId, preferredMethod);
        Order order = paymentService.createOrder(email, role, tokenType, cleanAdminId, placeId, payer);
        return new OrderResponse(order.get("id"), order.get("amount"), "INR");
    }

    @PostMapping("/confirm")
    @Operation(summary = "Confirm admin payment", description = "Confirms payment and generates an admin token.")
    @ApiResponse(responseCode = "200", description = "Token generated",
            content = @Content(schema = @Schema(implementation = TokenResponse.class)))
    @ApiResponse(responseCode = "404", description = "Payment not found")
    public TokenResponse confirmPayment(
            @RequestParam String orderId,
            @RequestParam String paymentId,
            @Parameter(description = "razorpay_signature returned by Razorpay checkout") @RequestParam String signature,
            @RequestParam String email,
            @RequestParam String tokenType
    ) {
        log.info("confirmPayment: orderId={}, paymentId={}, email={}, tokenType={}", orderId, paymentId, email, tokenType);
        Payment payment = paymentService.confirmPayment(orderId, paymentId, signature, Role.ADMIN, tokenType, email);
        Token token = paymentService.generateToken(payment.getCreatedForEmail(), tokenType, Role.ADMIN, false, null);
        paymentService.recordIssuedTokens(payment, List.of(token.getTokenValue()));
        return new TokenResponse(token.getTokenValue());
    }

    @PostMapping("/failed")
    @Operation(summary = "Record a failed payment attempt",
            description = "Called by the checkout page when Razorpay reports payment.failed; stores the reason on the order.")
    @ApiResponse(responseCode = "204", description = "Failure recorded")
    @ApiResponse(responseCode = "404", description = "Payment not found")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void paymentFailed(
            @RequestParam String orderId,
            @RequestParam(required = false) String paymentId,
            @RequestParam(required = false) String reason
    ) {
        paymentService.recordFailure(orderId, paymentId, reason);
    }

    @PostMapping("/confirm-provider")
    @Operation(summary = "Confirm provider payment", description = "Confirms payment and generates a provider token. Admin ID is extracted from Razorpay order notes.")
    @ApiResponse(responseCode = "200", description = "Token generated",
            content = @Content(schema = @Schema(implementation = TokenResponse.class)))
    @ApiResponse(responseCode = "404", description = "Payment not found")
    @ApiResponse(responseCode = "500", description = "Failed to retrieve admin ID")
    public TokenResponse confirmProviderPayment(
            @RequestParam String orderId,
            @RequestParam String paymentId,
            @Parameter(description = "razorpay_signature returned by Razorpay checkout") @RequestParam String signature,
            @RequestParam String providerEmail,
            @RequestParam String tokenType
    ) throws RazorpayException {
        log.info("confirmProviderPayment: orderId={}, paymentId={}, providerEmail={}, tokenType={}", orderId, paymentId, providerEmail, tokenType);
        Payment payment = paymentService.confirmPayment(orderId, paymentId, signature, Role.PROVIDER, tokenType, providerEmail);
        // The admin (if any) was stored on the order when it was created; independent providers have none.
        // Older orders without that field fall back to the Razorpay order notes.
        String adminId = payment.getCreatedByAdminId();
        if (adminId == null) {
            try {
                adminId = paymentService.getAdminIdFromOrder(orderId);
            } catch (RuntimeException e) {
                // The payment is already verified: an independent provider simply has no admin
                log.warn("Could not read admin from order notes | orderId={} | {}", orderId, e.getMessage());
            }
        }
        Token token = paymentService.generateToken(payment.getCreatedForEmail(), tokenType, Role.PROVIDER, true, adminId,
                payment.getPlaceId());
        paymentService.recordIssuedTokens(payment, List.of(token.getTokenValue()));
        return new TokenResponse(token.getTokenValue());
    }

    @PostMapping("/confirm-provider-bulk")
    @Operation(summary = "Bulk confirm provider payments", description = "Confirms a single payment and generates multiple provider tokens for the given emails. Admin ID is taken from authenticated user.")
    @ApiResponse(responseCode = "200", description = "List of generated tokens",
            content = @Content(schema = @Schema(implementation = TokenResponse.class)))
    @ApiResponse(responseCode = "404", description = "Payment not found")
    @AdminOnly
    public List<TokenResponse> confirmProviderPaymentBulk(
            @RequestParam String orderId,
            @RequestParam String paymentId,
            @Parameter(description = "razorpay_signature returned by Razorpay checkout") @RequestParam String signature,
            @RequestBody List<String> emails,
            @RequestParam String tokenType,
            Authentication authentication
    ) {
        String adminId = authentication.getName();
        log.info("confirmProviderPaymentBulk: orderId={}, paymentId={}, emails={}, tokenType={}, adminId={}", orderId, paymentId, emails, tokenType, adminId);
        if (emails == null || emails.isEmpty()) {
            throw new IllegalArgumentException("At least one provider email is required");
        }
        Payment payment = paymentService.confirmPayment(orderId, paymentId, signature, Role.PROVIDER, tokenType, null);
        if (payment.getCreatedByAdminId() != null && !payment.getCreatedByAdminId().equals(adminId)) {
            throw new AccessDeniedException("This order was not created by you");
        }
        if ((long) PaymentService.priceFor(tokenType) * emails.size() > payment.getAmount()) {
            throw new IllegalArgumentException("Paid amount does not cover " + emails.size() + " tokens");
        }

        List<String> tokenValues = emails.stream()
                .map(email -> paymentService.generateToken(email, tokenType, Role.PROVIDER, true, adminId))
                .map(Token::getTokenValue)
                .collect(Collectors.toList());
        paymentService.recordIssuedTokens(payment, tokenValues);
        return tokenValues.stream().map(TokenResponse::new).collect(Collectors.toList());
    }
}