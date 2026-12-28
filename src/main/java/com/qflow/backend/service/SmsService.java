package com.qflow.backend.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * Lightweight SMS notification service supporting Twilio's REST API via Java's built-in HttpClient.
 * When SMS is disabled or Twilio credentials are missing, messages are logged cleanly as a preview
 * so queue operations never fail in local development.
 */
@Slf4j
@Service
public class SmsService {

    @Value("${sms.enabled:false}")
    private boolean smsEnabled;

    @Value("${twilio.account-sid:}")
    private String twilioAccountSid;

    @Value("${twilio.auth-token:}")
    private String twilioAuthToken;

    @Value("${twilio.from-number:}")
    private String twilioFromNumber;

    @Value("${sms.default-country-code:+91}")
    private String defaultCountryCode = "+91";

    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(10))
            .build();

    public boolean isConfigured() {
        return smsEnabled
                && twilioAccountSid != null && !twilioAccountSid.isBlank()
                && twilioAuthToken != null && !twilioAuthToken.isBlank()
                && twilioFromNumber != null && !twilioFromNumber.isBlank();
    }

    /** Normalizes a phone number into E.164 format (e.g. "9876543210" -> "+919876543210"). */
    public String normalizePhoneNumber(String rawPhone) {
        if (rawPhone == null || rawPhone.isBlank()) {
            return null;
        }
        String digitsOnly = rawPhone.trim().replaceAll("[^0-9+]", "");
        if (digitsOnly.isEmpty()) {
            return null;
        }
        if (digitsOnly.startsWith("+")) {
            return digitsOnly;
        }
        String prefix = (defaultCountryCode == null || defaultCountryCode.isBlank()) ? "+91" : defaultCountryCode.trim();
        if (!prefix.startsWith("+")) {
            prefix = "+" + prefix;
        }
        if (digitsOnly.length() == 10) {
            return prefix + digitsOnly;
        }
        return "+" + digitsOnly;
    }

    public void sendSms(String rawPhoneNumber, String messageBody) {
        String toNumber = normalizePhoneNumber(rawPhoneNumber);
        if (toNumber == null || messageBody == null || messageBody.isBlank()) {
            return;
        }

        if (!isConfigured()) {
            log.info("[SMS-PREVIEW] To: {} | Message: {}", toNumber, messageBody);
            return;
        }

        try {
            String endpoint = "https://api.twilio.com/2010-04-01/Accounts/" + twilioAccountSid.trim() + "/Messages.json";
            String formBody = "To=" + encode(toNumber)
                    + "&From=" + encode(twilioFromNumber.trim())
                    + "&Body=" + encode(messageBody);

            String basicAuth = Base64.getEncoder().encodeToString(
                    (twilioAccountSid.trim() + ":" + twilioAuthToken.trim()).getBytes(StandardCharsets.UTF_8)
            );

            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(endpoint))
                    .timeout(Duration.ofSeconds(15))
                    .header("Authorization", "Basic " + basicAuth)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody))
                    .build();

            HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 200 && response.statusCode() < 300) {
                log.info("SMS sent successfully to {}", toNumber);
            } else {
                log.warn("Twilio SMS failed (HTTP {}) for {}: {}", response.statusCode(), toNumber, response.body());
            }
        } catch (Exception e) {
            log.error("Failed to send SMS to {}: {}", toNumber, e.getMessage());
        }
    }

    public void sendTokenGeneratedSms(String phone, String customerName, String tokenId, String queueName,
                                      String placeName, String currentServing, int perTokenMinutes,
                                      int position, String trackingUrl) {
        String msg = String.format(
                "QFlow: Hi %s, your token %s for %s at %s is generated! Currently serving: %s. Est. time for 1 token: %d min. Your position: #%d. Track: %s",
                safeText(customerName, "Guest"),
                tokenId,
                safeText(queueName, "Queue"),
                safeText(placeName, "Place"),
                currentServing,
                perTokenMinutes,
                position,
                trackingUrl
        );
        sendSms(phone, msg);
    }

    public void sendNextTurnSms(String phone, String customerName, String tokenId, String queueName,
                                String placeName, String currentServing, int perTokenMinutes,
                                String trackingUrl) {
        String msg = String.format(
                "QFlow Alert: Hi %s, YOU ARE NEXT! Token %s for %s at %s is next to be served (serving: %s, ~%d min/token). Please be ready at the counter. %s",
                safeText(customerName, "Guest"),
                tokenId,
                safeText(queueName, "Queue"),
                safeText(placeName, "Place"),
                currentServing,
                perTokenMinutes,
                trackingUrl
        );
        sendSms(phone, msg);
    }

    public void sendTokenCompletedSms(String phone, String customerName, String tokenId,
                                      String queueName, String placeName) {
        String msg = String.format(
                "QFlow: Thank you %s for visiting %s (%s). Your token %s is completed. We look forward to serving you again!",
                safeText(customerName, "Guest"),
                safeText(placeName, "Place"),
                safeText(queueName, "Queue"),
                tokenId
        );
        sendSms(phone, msg);
    }

    private String encode(String value) {
        return URLEncoder.encode(value, StandardCharsets.UTF_8);
    }

    private String safeText(String value, String fallback) {
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }
}
