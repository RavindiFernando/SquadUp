package dev.squadup.wallet.api;

import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import dev.squadup.wallet.gateway.WebhookSignature;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;
import dev.squadup.wallet.wallet.WalletService;
import tools.jackson.databind.json.JsonMapper;

/**
 * Receives events from the (mock) payment gateway. The raw body is verified against the
 * {@code X-Gateway-Signature} header before it is even parsed.
 */
@RestController
@RequestMapping("/api/gateway")
public class GatewayWebhookController {

    public static final String SIGNATURE_HEADER = "X-Gateway-Signature";

    /** One webhook event. Top-up fields are set for {@code topup.succeeded}; {@code refundId} for refund events. */
    public record GatewayEvent(String type, String paymentId, UUID squadId, UUID memberId, TopupMethod method,
                               Long amountCents, Long refundId, String gatewayRef) {
    }

    private final WebhookSignature signature;
    private final WalletService wallet;
    private final JsonMapper json;

    public GatewayWebhookController(WebhookSignature signature, WalletService wallet, JsonMapper json) {
        this.signature = signature;
        this.wallet = wallet;
        this.json = json;
    }

    @PostMapping("/webhooks")
    public ResponseEntity<Void> receive(@RequestHeader(value = SIGNATURE_HEADER, required = false) String sig,
                                        @RequestBody String body) {
        if (!signature.verify(body, sig)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        GatewayEvent event = json.readValue(body, GatewayEvent.class);
        switch (event.type()) {
            case "topup.succeeded" -> wallet.confirmTopup(event.paymentId(), event.squadId(), event.memberId(),
                    event.method(), event.amountCents());
            case "refund.sent" -> wallet.markRefundSent(event.refundId(), event.gatewayRef());
            case "refund.succeeded" -> wallet.confirmRefund(event.refundId());
            case "refund.failed" -> wallet.failRefund(event.refundId());
            default -> throw new IllegalArgumentException("Unknown gateway event type " + event.type());
        }
        return ResponseEntity.noContent().build();
    }
}
