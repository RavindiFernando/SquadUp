package dev.squadup.wallet.gateway.mock;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;

import dev.squadup.wallet.api.GatewayWebhookController;
import dev.squadup.wallet.gateway.PaymentGateway.GatewayRefund;
import dev.squadup.wallet.gateway.PaymentGateway.Payment;
import dev.squadup.wallet.gateway.PaymentGateway.PaymentRequest;
import dev.squadup.wallet.gateway.PaymentGateway.RefundRequest;
import dev.squadup.wallet.gateway.PaymentGateway.RefundStatus;
import dev.squadup.wallet.gateway.WebhookSignature;
import jakarta.annotation.PreDestroy;
import tools.jackson.databind.json.JsonMapper;

/**
 * A local stand-in for a payment gateway (card, LankaQR, bank transfer). No real money moves.
 *
 * <p>It keeps payments and refunds in memory, honours idempotency keys, and reports results by
 * HMAC-signed webhooks, like a real gateway. {@code POST /mock-gateway/payments/{id}/pay} plays the
 * member completing checkout. Refunds settle after {@code squadup.mock-gateway.settle-delay};
 * a refund of an amount ending in 13 cents fails, so the failure path can be demonstrated.
 */
@RestController
@RequestMapping("/mock-gateway")
@ConditionalOnProperty(name = "squadup.mock-gateway.enabled", havingValue = "true")
public class MockGatewayController {

    private record StoredPayment(String paymentId, PaymentRequest request, String checkoutUrl) {
    }

    private record StoredRefund(RefundRequest request, String gatewayRef, RefundStatus status) {
    }

    private static final Logger log = LoggerFactory.getLogger(MockGatewayController.class);

    private final Map<String, StoredPayment> paymentsByKey = new ConcurrentHashMap<>();
    private final Map<String, StoredPayment> paymentsById = new ConcurrentHashMap<>();
    private final Map<String, StoredRefund> refundsByKey = new ConcurrentHashMap<>();
    private final ScheduledExecutorService settler = Executors.newSingleThreadScheduledExecutor();

    private final WebhookSignature signature;
    private final JsonMapper json;
    private final RestClient http;
    private final Environment environment;
    private final Duration settleDelay;

    public MockGatewayController(WebhookSignature signature, JsonMapper json, RestClient.Builder http, Environment environment,
                                 @Value("${squadup.mock-gateway.settle-delay:1s}") Duration settleDelay) {
        this.signature = signature;
        this.json = json;
        this.http = http.build();
        this.environment = environment;
        this.settleDelay = settleDelay;
    }

    @PostMapping("/payments")
    public Payment createPayment(@RequestHeader("Idempotency-Key") String key, @RequestBody PaymentRequest request) {
        StoredPayment payment = paymentsByKey.computeIfAbsent(key, k -> {
            String id = "pay_" + UUID.randomUUID().toString().replace("-", "");
            StoredPayment created = new StoredPayment(id, request, "/mock-gateway/checkout/" + id);
            paymentsById.put(id, created);
            return created;
        });
        return new Payment(payment.paymentId(), payment.checkoutUrl());
    }

    /** The member pays at checkout. Calling it again re-delivers the webhook, as real gateways sometimes do. */
    @PostMapping("/payments/{paymentId}/pay")
    public ResponseEntity<Map<String, String>> pay(@PathVariable String paymentId) {
        StoredPayment payment = paymentsById.get(paymentId);
        if (payment == null) {
            return ResponseEntity.notFound().build();
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", "topup.succeeded");
        event.put("paymentId", paymentId);
        event.put("squadId", payment.request().metadata().get("squadId"));
        event.put("memberId", payment.request().metadata().get("memberId"));
        event.put("method", payment.request().method());
        event.put("amountCents", payment.request().amountCents());
        deliver(event);
        return ResponseEntity.ok(Map.of("paymentId", paymentId, "status", "SUCCEEDED"));
    }

    @PostMapping("/refunds")
    public GatewayRefund refund(@RequestHeader("Idempotency-Key") String key, @RequestBody RefundRequest request) {
        StoredRefund refund = refundsByKey.computeIfAbsent(key, k -> {
            StoredRefund created = new StoredRefund(request, "re_" + UUID.randomUUID().toString().replace("-", ""),
                    RefundStatus.PENDING);
            settler.schedule(() -> settle(k), settleDelay.toMillis(), TimeUnit.MILLISECONDS);
            return created;
        });
        return new GatewayRefund(refund.gatewayRef(), refund.status());
    }

    @GetMapping("/refunds/{key}")
    public ResponseEntity<GatewayRefund> refundStatus(@PathVariable String key) {
        StoredRefund refund = refundsByKey.get(key);
        return refund == null ? ResponseEntity.notFound().build()
                : ResponseEntity.ok(new GatewayRefund(refund.gatewayRef(), refund.status()));
    }

    @PreDestroy
    void shutdown() {
        settler.shutdownNow();
    }

    private void settle(String key) {
        StoredRefund refund = refundsByKey.get(key);
        boolean fails = refund.request().amountCents() % 100 == 13;
        StoredRefund settled = new StoredRefund(refund.request(), refund.gatewayRef(),
                fails ? RefundStatus.FAILED : RefundStatus.SUCCEEDED);
        refundsByKey.put(key, settled);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("type", fails ? "refund.failed" : "refund.succeeded");
        event.put("refundId", refund.request().refundId());
        event.put("gatewayRef", refund.gatewayRef());
        deliver(event);
    }

    private void deliver(Map<String, Object> event) {
        String body = json.writeValueAsString(event);
        String url = environment.getRequiredProperty("squadup.mock-gateway.webhook-url");
        for (int attempt = 1; attempt <= 3; attempt++) {
            try {
                http.post().uri(url)
                        .header(GatewayWebhookController.SIGNATURE_HEADER, signature.sign(body))
                        .header("Content-Type", "application/json")
                        .body(body)
                        .retrieve()
                        .toBodilessEntity();
                return;
            } catch (RuntimeException e) {
                log.warn("Mock gateway webhook delivery {} of 3 failed: {}", attempt, e.getMessage());
            }
        }
    }
}
