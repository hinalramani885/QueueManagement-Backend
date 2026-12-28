package com.qflow.backend.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class EmailService {

    private final JavaMailSender mailSender;

    /** The one QFlow address users contact: shown in every e-mail and used as Reply-To. */
    @Value("${app.support-email:qflowapplication@gmail.com}")
    private String supportEmail;

    /** Account the SMTP server authenticates as (Gmail only lets this account be the sender). */
    @Value("${spring.mail.username:}")
    private String mailUsername;

    /**
     * Applies the QFlow sender details to an e-mail: shown as "QFlow", replies go to the support address.
     * The From address is the SMTP account (Gmail rewrites any other From); set MAIL_USERNAME to the
     * support address to send from it as well.
     */
    void applyQFlowSender(MimeMessageHelper helper) throws MessagingException {
        String from = mailUsername != null && !mailUsername.isBlank() ? mailUsername : supportEmail;
        try {
            helper.setFrom(new InternetAddress(from, "QFlow"));
            helper.setReplyTo(new InternetAddress(supportEmail, "QFlow Support"));
        } catch (java.io.UnsupportedEncodingException e) {
            helper.setFrom(from);
            helper.setReplyTo(supportEmail);
        }
    }

    public String getSupportEmail() {
        return supportEmail;
    }

    public void sendOtpEmail(String toEmail, String otp) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail);
            helper.setSubject("QFlow | OTP for Password Reset");

            // Load HTML template from resources
            String htmlTemplate = loadHtmlTemplate("templates/otp-template.html");
            String processedHtml = htmlTemplate.replace("{{OTP}}", otp);

            helper.setText(processedHtml, true); // HTML content

            mailSender.send(message);
            log.info("OTP email sent successfully to {}", toEmail);

        } catch (MessagingException e) {
            log.error("Failed to send OTP email to {}", toEmail, e);
        } catch (Exception e) {
            log.error("Error reading OTP HTML template", e);
        }
    }

    private String loadHtmlTemplate(String path) throws Exception {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource(path).getInputStream(), StandardCharsets.UTF_8))) {
            // Every template can show the support address with {{SUPPORT_EMAIL}}
            return reader.lines().collect(Collectors.joining("\n")).replace("{{SUPPORT_EMAIL}}", supportEmail);
        }
    }

    public void sendUpcomingTokenEmail(String toEmail, String tokenId, String serviceName, int minutes, String queueId, String appBaseUrl) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail);
            helper.setSubject("QFlow – Your turn is coming up!");

            String liveTrackingLink = appBaseUrl + "/customer/queue/" + queueId;
            String htmlTemplate = loadHtmlTemplate("templates/upcoming-token-template.html");
            String processedHtml = htmlTemplate
                    .replace("{{TOKEN_ID}}", tokenId)
                    .replace("{{SERVICE_NAME}}", serviceName)
                    .replace("{{MINUTES}}", String.valueOf(minutes))
                    .replace("{{LIVE_TRACKING_LINK}}", liveTrackingLink)
                    .replace("{{APP_URL}}", appBaseUrl);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Upcoming token email sent to {}", toEmail);
        } catch (Exception e) {
            log.error("Failed to send upcoming token email to {}", toEmail, e);
        }
    }

    public void sendAlertEmail(String toEmail, String adminName, int threshold, List<String> queueSummaries, String appBaseUrl) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail);
            helper.setSubject("QFlow Alert – Queue threshold exceeded");

            // Build the list of queues as HTML
            StringBuilder queuesHtml = new StringBuilder();
            for (String summary : queueSummaries) {
                queuesHtml.append(summary);
            }

            String htmlTemplate = loadHtmlTemplate("templates/alert-template.html");
            String processedHtml = htmlTemplate
                    .replace("{{ADMIN_NAME}}", adminName)
                    .replace("{{THRESHOLD}}", String.valueOf(threshold))
                    .replace("{{QUEUES_LIST}}", queuesHtml.toString())
                    .replace("{{APP_URL}}", appBaseUrl);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Alert email sent to {}", toEmail);
        } catch (Exception e) {
            log.error("Failed to send alert email to {}", toEmail, e);
        }
    }

    public void sendVerificationOtpEmail(String toEmail, String otp) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail);
            helper.setSubject("QFlow – Verify Your Email");

            String htmlTemplate = loadHtmlTemplate("templates/verification-template.html");
            String processedHtml = htmlTemplate.replace("{{OTP}}", otp);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Verification email sent to {}", toEmail);
        } catch (Exception e) {
            log.error("Failed to send verification email", e);
        }
    }

    public void sendPasswordResetLink(String toEmail, String resetLink) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail);
            helper.setSubject("QFlow – Password Reset Requested by Admin");

            String htmlTemplate = loadHtmlTemplate("templates/password-reset-link-template.html");
            String processedHtml = htmlTemplate.replace("{{RESET_LINK}}", resetLink);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Password reset link email sent to {}", toEmail);
        } catch (Exception e) {
            log.error("Failed to send password reset link email", e);
            throw new RuntimeException("Failed to send reset email", e);
        }
    }

    public void sendTokenGeneratedEmail(String toEmail, String customerName, String tokenId, String queueName,
                                        String placeName, String providerName, String currentServing,
                                        int perTokenMinutes, int position, int peopleAhead,
                                        int estimatedWait, String liveTrackingLink) {
        if (toEmail == null || toEmail.isBlank()) {
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail.trim());
            helper.setSubject("QFlow – Your Token " + tokenId + " is Generated (" + queueName + ")");

            String htmlTemplate = loadHtmlTemplate("templates/guest-token-generated-template.html");
            String processedHtml = htmlTemplate
                    .replace("{{CUSTOMER_NAME}}", escapeHtml(customerName, "Customer"))
                    .replace("{{TOKEN_ID}}", escapeHtml(tokenId, ""))
                    .replace("{{QUEUE_NAME}}", escapeHtml(queueName, "Queue"))
                    .replace("{{PLACE_NAME}}", escapeHtml(placeName, "Place"))
                    .replace("{{PROVIDER_NAME}}", escapeHtml(providerName, "QFlow Provider"))
                    .replace("{{CURRENT_SERVING}}", escapeHtml(currentServing, "Queue has not started yet"))
                    .replace("{{PER_TOKEN_MINUTES}}", String.valueOf(perTokenMinutes))
                    .replace("{{POSITION}}", String.valueOf(position))
                    .replace("{{PEOPLE_AHEAD}}", String.valueOf(peopleAhead))
                    .replace("{{ESTIMATED_WAIT}}", String.valueOf(estimatedWait))
                    .replace("{{LIVE_TRACKING_LINK}}", liveTrackingLink);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Token generated email sent to {} for token {}", toEmail, tokenId);
        } catch (Exception e) {
            log.error("Failed to send token generated email to {}: {}", toEmail, e.getMessage());
        }
    }

    public void sendNextTurnEmail(String toEmail, String customerName, String tokenId, String queueName,
                                  String placeName, String providerName, String currentServing,
                                  int perTokenMinutes, String liveTrackingLink) {
        if (toEmail == null || toEmail.isBlank()) {
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail.trim());
            helper.setSubject("QFlow Alert – You Are Next! Token " + tokenId + " (" + queueName + ")");

            String htmlTemplate = loadHtmlTemplate("templates/next-turn-template.html");
            String processedHtml = htmlTemplate
                    .replace("{{CUSTOMER_NAME}}", escapeHtml(customerName, "Customer"))
                    .replace("{{TOKEN_ID}}", escapeHtml(tokenId, ""))
                    .replace("{{QUEUE_NAME}}", escapeHtml(queueName, "Queue"))
                    .replace("{{PLACE_NAME}}", escapeHtml(placeName, "Place"))
                    .replace("{{PROVIDER_NAME}}", escapeHtml(providerName, "QFlow Provider"))
                    .replace("{{CURRENT_SERVING}}", escapeHtml(currentServing, "Queue has not started yet"))
                    .replace("{{PER_TOKEN_MINUTES}}", String.valueOf(perTokenMinutes))
                    .replace("{{LIVE_TRACKING_LINK}}", liveTrackingLink);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Next turn email sent to {} for token {}", toEmail, tokenId);
        } catch (Exception e) {
            log.error("Failed to send next turn email to {}: {}", toEmail, e.getMessage());
        }
    }

    public void sendTokenCompletedEmail(String toEmail, String customerName, String tokenId, String queueName,
                                        String placeName, String providerName, String completedAtFormatted,
                                        String appUrl) {
        if (toEmail == null || toEmail.isBlank()) {
            return;
        }
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, true, "UTF-8");
            applyQFlowSender(helper);

            helper.setTo(toEmail.trim());
            helper.setSubject("Thank You for Visiting " + placeName + " – QFlow (" + tokenId + ")");

            String htmlTemplate = loadHtmlTemplate("templates/token-completed-template.html");
            String processedHtml = htmlTemplate
                    .replace("{{CUSTOMER_NAME}}", escapeHtml(customerName, "Customer"))
                    .replace("{{TOKEN_ID}}", escapeHtml(tokenId, ""))
                    .replace("{{QUEUE_NAME}}", escapeHtml(queueName, "Queue"))
                    .replace("{{PLACE_NAME}}", escapeHtml(placeName, "Place"))
                    .replace("{{PROVIDER_NAME}}", escapeHtml(providerName, "QFlow Provider"))
                    .replace("{{COMPLETED_AT}}", escapeHtml(completedAtFormatted, "Just now"))
                    .replace("{{APP_URL}}", appUrl);

            helper.setText(processedHtml, true);
            mailSender.send(message);
            log.info("Thank you completion email sent to {} for token {}", toEmail, tokenId);
        } catch (Exception e) {
            log.error("Failed to send token completed email to {}: {}", toEmail, e.getMessage());
        }
    }

    private String escapeHtml(String value, String fallback) {
        String text = (value == null || value.isBlank()) ? fallback : value.trim();
        return text
                .replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;")
                .replace("'", "&#39;");
    }
}
