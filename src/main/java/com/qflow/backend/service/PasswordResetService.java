package com.qflow.backend.service;

import com.qflow.backend.dto.ForgotPasswordRequest;
import com.qflow.backend.dto.ResetPasswordRequest;
import com.qflow.backend.dto.VerifyOtpRequest;
import com.qflow.backend.model.OtpDocument;
import com.qflow.backend.model.User;
import com.qflow.backend.repository.OtpRepository;
import com.qflow.backend.repository.UserRepository;
import com.qflow.backend.security.OtpVerificationStore;
import jakarta.mail.MessagingException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Optional;
import java.util.Random;

@Slf4j
@Service
@RequiredArgsConstructor
public class PasswordResetService {

    private final UserRepository userRepository;
    private final OtpRepository otpRepository;
    private final PasswordEncoder passwordEncoder;
    private final EmailService emailService;
    private final OtpVerificationStore otpVerificationStore;

    public String sendOtp(ForgotPasswordRequest request) throws MessagingException {
        String email = normalizeEmail(request.getEmail());
        log.info("sendOtp for email: {}", email);
        Optional<User> user = userRepository.findByEmail(email);
        if (user.isEmpty()) {
            log.warn("User not found for email: {}", email);
            throw new RuntimeException("User not found");
        }

        // Clean previous OTPs
        otpRepository.deleteByEmail(email);

        // Generate OTP
        String otp = String.valueOf(new Random().nextInt(900000) + 100000); // 6-digit

        // Save OTP
        OtpDocument otpDoc = OtpDocument.builder()
                .email(email)
                .otp(otp)
                .expiryTime(LocalDateTime.now().plusMinutes(5))
                .build();
        otpRepository.save(otpDoc);
        log.debug("OTP saved for email: {}", email);

        // Send OTP via email
        emailService.sendOtpEmail(email, otp);
        log.info("OTP sent to email: {}", email);

        return "OTP sent to email";
    }

    public String verifyOtp(VerifyOtpRequest request) {
        String email = normalizeEmail(request.getEmail());
        log.info("verifyOtp for email: {}", email);
        Optional<OtpDocument> otpDocOpt = otpRepository.findByEmail(email);
        if (otpDocOpt.isEmpty()) {
            log.warn("OTP not found for email: {}", email);
            throw new RuntimeException("OTP not found");
        }

        OtpDocument otpDoc = otpDocOpt.get();
        if (!otpDoc.getOtp().equals(request.getOtp())) {
            log.warn("Invalid OTP for email: {}", email);
            throw new RuntimeException("Invalid OTP");
        }

        if (otpDoc.getExpiryTime().isBefore(LocalDateTime.now())) {
            log.warn("OTP expired for email: {}", email);
            throw new RuntimeException("OTP expired");
        }

        otpVerificationStore.markVerified(email);
        log.info("OTP verified for email: {}", email);
        return "OTP verified";
    }

    public String resetPassword(ResetPasswordRequest request) {
        String email = normalizeEmail(request.getEmail());
        log.info("resetPassword for email: {}", email);
        if (!request.getNewPassword().equals(request.getConfirmPassword())) {
            log.warn("Passwords do not match for email: {}", email);
            throw new RuntimeException("Passwords do not match");
        }

        if (!otpVerificationStore.isVerified(email)) {
            log.warn("OTP not verified for email: {}", email);
            throw new RuntimeException("OTP not verified for this email");
        }

        Optional<User> userOpt = userRepository.findByEmail(email);
        if (userOpt.isEmpty()) {
            log.warn("User not found for email: {}", email);
            throw new RuntimeException("User not found");
        }

        User user = userOpt.get();
        user.setPassword(passwordEncoder.encode(request.getNewPassword()));
        userRepository.save(user);
        log.info("Password reset for user: {}", user.getId());

        otpVerificationStore.remove(email);
        otpRepository.deleteByEmail(email);
        log.debug("OTP verification removed for email: {}", email);

        return "Password reset successful";
    }

    private static String normalizeEmail(String email) {
        return email == null ? null : email.trim().toLowerCase(Locale.ROOT);
    }
}