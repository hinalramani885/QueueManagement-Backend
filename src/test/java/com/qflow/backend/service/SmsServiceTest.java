package com.qflow.backend.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class SmsServiceTest {

    private final SmsService smsService = new SmsService();

    @Test
    void normalizePhoneNumberAddsDefaultCountryCodeForTenDigits() {
        assertEquals("+919876543210", smsService.normalizePhoneNumber("9876543210"));
        assertEquals("+919876543210", smsService.normalizePhoneNumber("98765 43210"));
        assertEquals("+14155551234", smsService.normalizePhoneNumber("+1 415-555-1234"));
        assertNull(smsService.normalizePhoneNumber(""));
        assertNull(smsService.normalizePhoneNumber(null));
    }

    @Test
    void sendSmsMethodsDoNotThrowWhenUnconfigured() {
        assertFalse(smsService.isConfigured());
        assertDoesNotThrow(() -> smsService.sendTokenGeneratedSms(
                "9876543210", "Rahul", "T-001", "OPD", "City Clinic",
                "Queue has not started yet", 5, 1, "https://localhost:5173/join/queue/ABC"
        ));
        assertDoesNotThrow(() -> smsService.sendNextTurnSms(
                "9876543210", "Rahul", "T-001", "OPD", "City Clinic",
                "T-001", 5, "https://localhost:5173/join/queue/ABC"
        ));
        assertDoesNotThrow(() -> smsService.sendTokenCompletedSms(
                "9876543210", "Rahul", "T-001", "OPD", "City Clinic"
        ));
    }
}
