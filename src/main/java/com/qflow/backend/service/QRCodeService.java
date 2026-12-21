package com.qflow.backend.service;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageConfig;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.EnumMap;
import java.util.Map;

@Slf4j
@Service
public class QRCodeService {

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String TOKEN_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789";

    /** Generates a URL-safe, unguessable unique token for a place QR code. */
    public String generateUniqueQrToken() {
        StringBuilder sb = new StringBuilder(16);
        for (int i = 0; i < 16; i++) {
            sb.append(TOKEN_ALPHABET.charAt(RANDOM.nextInt(TOKEN_ALPHABET.length())));
        }
        return sb.toString();
    }

    public byte[] generateQRCode(String text, int width, int height) {
        try {
            BufferedImage image = createQrImage(text, width, height);
            ByteArrayOutputStream pngOutputStream = new ByteArrayOutputStream();
            ImageIO.write(image, "PNG", pngOutputStream);
            return pngOutputStream.toByteArray();
        } catch (WriterException | IOException e) {
            log.error("Error generating QR code", e);
            throw new RuntimeException("Failed to generate QR code", e);
        }
    }

    public String generateQRCodeBase64(String text, int width, int height) {
        byte[] pngBytes = generateQRCode(text, width, height);
        return Base64.getEncoder().encodeToString(pngBytes);
    }

    /**
     * Renders a crisp, print-ready PNG poster containing the brand header, place name,
     * provider name, optional address, high-contrast QR code, and scan instructions.
     */
    public byte[] generatePlaceQRPoster(String qrContent, String placeName, String providerName,
                                        String address, String shortCode) {
        try {
            int width = 900;
            int height = 1220;
            BufferedImage poster = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = poster.createGraphics();

            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);

            // Soft neutral background
            g.setColor(new Color(245, 247, 252));
            g.fillRect(0, 0, width, height);

            // White rounded card
            int cardX = 50;
            int cardY = 45;
            int cardW = width - 100;
            int cardH = height - 90;
            g.setColor(new Color(226, 232, 240));
            g.fill(new RoundRectangle2D.Double(cardX + 4, cardY + 8, cardW, cardH, 36, 36));
            g.setColor(Color.WHITE);
            g.fill(new RoundRectangle2D.Double(cardX, cardY, cardW, cardH, 36, 36));

            // Top gradient header banner
            GradientPaint bannerGrad = new GradientPaint(
                    cardX, cardY, new Color(37, 99, 235),
                    cardX + cardW, cardY + 190, new Color(79, 70, 229)
            );
            g.setPaint(bannerGrad);
            g.fill(new RoundRectangle2D.Double(cardX, cardY, cardW, 190, 36, 36));
            g.fillRect(cardX, cardY + 140, cardW, 50);

            // Brand pill & tagline
            g.setColor(Color.WHITE);
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 50));
            drawCenteredString(g, "QFlow", cardX, cardW, cardY + 95);

            g.setColor(new Color(224, 231, 255));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 23));
            drawCenteredString(g, "SMART QUEUE MANAGEMENT", cardX, cardW, cardY + 145);

            // Place Name (wrapped if long)
            int cursorY = cardY + 265;
            g.setColor(new Color(15, 23, 42));
            Font placeFont = new Font(Font.SANS_SERIF, Font.BOLD, 42);
            g.setFont(placeFont);
            String safePlaceName = (placeName == null || placeName.isBlank()) ? "Place" : placeName.trim();
            cursorY = drawWrappedCentered(g, safePlaceName, cardX + 45, cardW - 90, cursorY, 50, 2);

            // Provider badge line
            String safeProvider = (providerName == null || providerName.isBlank()) ? "QFlow Provider" : providerName.trim();
            g.setColor(new Color(71, 85, 105));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 24));
            cursorY += 16;
            drawCenteredString(g, "Provider: " + safeProvider, cardX + 40, cardW - 80, cursorY);

            // Optional Address line
            if (address != null && !address.isBlank()) {
                g.setColor(new Color(100, 116, 139));
                g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 19));
                cursorY += 36;
                cursorY = drawWrappedCentered(g, address.trim(), cardX + 60, cardW - 120, cursorY, 26, 2);
            }

            // QR container frame
            int qrBoxSize = 510;
            int qrBoxX = cardX + (cardW - qrBoxSize) / 2;
            int qrBoxY = Math.max(cursorY + 34, cardY + 410);
            if (qrBoxY + qrBoxSize > cardY + cardH - 185) {
                qrBoxY = cardY + cardH - 185 - qrBoxSize;
            }

            g.setColor(new Color(248, 250, 252));
            g.fill(new RoundRectangle2D.Double(qrBoxX, qrBoxY, qrBoxSize, qrBoxSize, 28, 28));
            g.setColor(new Color(203, 213, 225));
            g.setStroke(new BasicStroke(3f));
            g.draw(new RoundRectangle2D.Double(qrBoxX, qrBoxY, qrBoxSize, qrBoxSize, 28, 28));

            int qrSize = 450;
            BufferedImage qrImage = createQrImage(qrContent, qrSize, qrSize);
            g.drawImage(qrImage, qrBoxX + (qrBoxSize - qrSize) / 2, qrBoxY + (qrBoxSize - qrSize) / 2, null);

            // Instruction footer
            int footerY = qrBoxY + qrBoxSize + 60;
            g.setColor(new Color(37, 99, 235));
            g.setFont(new Font(Font.SANS_SERIF, Font.BOLD, 31));
            drawCenteredString(g, "Scan to Join Queue", cardX, cardW, footerY);

            g.setColor(new Color(71, 85, 105));
            g.setFont(new Font(Font.SANS_SERIF, Font.PLAIN, 22));
            drawCenteredString(g, "Fill your details & get your live token instantly", cardX + 30, cardW - 60, footerY + 40);

            if (shortCode != null && !shortCode.isBlank()) {
                g.setColor(new Color(148, 163, 184));
                g.setFont(new Font(Font.MONOSPACED, Font.BOLD, 20));
                drawCenteredString(g, "CODE: " + shortCode, cardX, cardW, footerY + 84);
            }

            g.dispose();

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ImageIO.write(poster, "PNG", out);
            return out.toByteArray();
        } catch (WriterException | IOException e) {
            log.error("Error generating place QR poster", e);
            throw new RuntimeException("Failed to generate place QR poster", e);
        }
    }

    private BufferedImage createQrImage(String text, int width, int height) throws WriterException {
        Map<EncodeHintType, Object> hints = new EnumMap<>(EncodeHintType.class);
        hints.put(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.H);
        hints.put(EncodeHintType.CHARACTER_SET, "UTF-8");
        hints.put(EncodeHintType.MARGIN, 2);

        QRCodeWriter qrCodeWriter = new QRCodeWriter();
        BitMatrix bitMatrix = qrCodeWriter.encode(text, BarcodeFormat.QR_CODE, width, height, hints);
        MatrixToImageConfig config = new MatrixToImageConfig(0xFF0F172A, 0xFFFFFFFF);
        return MatrixToImageWriter.toBufferedImage(bitMatrix, config);
    }

    private void drawCenteredString(Graphics2D g, String text, int areaX, int areaW, int y) {
        FontMetrics fm = g.getFontMetrics();
        int textX = areaX + (areaW - fm.stringWidth(text)) / 2;
        g.drawString(text, textX, y);
    }

    private int drawWrappedCentered(Graphics2D g, String text, int areaX, int areaW, int startY,
                                    int lineHeight, int maxLines) {
        FontMetrics fm = g.getFontMetrics();
        String[] words = text.split("\\s+");
        StringBuilder line = new StringBuilder();
        int y = startY;
        int lineCount = 0;

        for (int i = 0; i < words.length; i++) {
            String candidate = line.length() == 0 ? words[i] : line + " " + words[i];
            if (fm.stringWidth(candidate) <= areaW) {
                line = new StringBuilder(candidate);
            } else {
                if (lineCount == maxLines - 1) {
                    String truncated = line.toString();
                    while (truncated.length() > 3 && fm.stringWidth(truncated + "...") > areaW) {
                        truncated = truncated.substring(0, truncated.length() - 1);
                    }
                    drawCenteredString(g, truncated + "...", areaX, areaW, y);
                    return y;
                }
                drawCenteredString(g, line.toString(), areaX, areaW, y);
                y += lineHeight;
                lineCount++;
                line = new StringBuilder(words[i]);
            }
        }
        if (line.length() > 0) {
            drawCenteredString(g, line.toString(), areaX, areaW, y);
        }
        return y;
    }
}
