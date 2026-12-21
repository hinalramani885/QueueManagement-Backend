package com.qflow.backend.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import static org.junit.jupiter.api.Assertions.*;

class QRCodeServiceTest {

    private final QRCodeService qrCodeService = new QRCodeService();

    @Test
    void generateUniqueQrTokenIsUrlSafeAndUnique() {
        String first = qrCodeService.generateUniqueQrToken();
        String second = qrCodeService.generateUniqueQrToken();

        assertEquals(16, first.length());
        assertNotEquals(first, second);
        assertTrue(first.matches("[A-Za-z0-9]+"));
    }

    @Test
    void generateQrCodeProducesValidPng() throws Exception {
        byte[] bytes = qrCodeService.generateQRCode("https://localhost:5173/join/TESTTOKEN123456", 300, 300);
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));

        assertNotNull(img);
        assertEquals(300, img.getWidth());
        assertEquals(300, img.getHeight());
    }

    @Test
    void generatePlaceQrPosterProducesValidPosterPng() throws Exception {
        byte[] bytes = qrCodeService.generatePlaceQRPoster(
                "https://localhost:5173/join/TESTTOKEN123456",
                "City Care Clinic",
                "Dr. Hinal Shah",
                "123 Main Road, Ahmedabad",
                "TESTTOKEN123456"
        );
        BufferedImage img = ImageIO.read(new ByteArrayInputStream(bytes));

        assertNotNull(img);
        assertEquals(900, img.getWidth());
        assertEquals(1220, img.getHeight());
    }
}
