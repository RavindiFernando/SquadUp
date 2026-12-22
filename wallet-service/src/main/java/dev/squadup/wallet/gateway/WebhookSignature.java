package dev.squadup.wallet.gateway;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import org.springframework.stereotype.Component;

/** HMAC-SHA256 signatures on gateway webhooks, checked before any top-up is credited. */
@Component
public class WebhookSignature {

    private final byte[] secret;

    public WebhookSignature(GatewayProperties properties) {
        if (properties.webhookSecret() == null || properties.webhookSecret().isBlank()) {
            throw new IllegalStateException("squadup.gateway.webhook-secret must be set");
        }
        this.secret = properties.webhookSecret().getBytes(StandardCharsets.UTF_8);
    }

    public String sign(String body) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Constant-time comparison, so the check leaks nothing about the expected signature. */
    public boolean verify(String body, String signatureHex) {
        if (signatureHex == null) {
            return false;
        }
        return MessageDigest.isEqual(sign(body).getBytes(StandardCharsets.US_ASCII),
                signatureHex.trim().toLowerCase().getBytes(StandardCharsets.US_ASCII));
    }
}
