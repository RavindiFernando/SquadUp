package dev.squadup.wallet.gateway;

import java.util.Map;
import java.util.Optional;

/**
 * The only way the Wallet talks to a payment gateway. Every call carries an idempotency key, so a
 * retry after a time-out can never create a second payment or refund.
 */
public interface PaymentGateway {

    record PaymentRequest(String idempotencyKey, long amountCents, String method, Map<String, String> metadata) {
    }

    record Payment(String paymentId, String checkoutUrl) {
    }

    record RefundRequest(String idempotencyKey, String paymentId, long amountCents, long refundId) {
    }

    enum RefundStatus { PENDING, SUCCEEDED, FAILED }

    record GatewayRefund(String gatewayRef, RefundStatus status) {
    }

    /** Starts a payment the member completes at the gateway; the result arrives by webhook. */
    Payment createPayment(PaymentRequest request);

    /** Asks the gateway to refund part of a payment; settlement arrives by webhook. */
    GatewayRefund sendRefund(RefundRequest request);

    /** The gateway's view of a refund, by our idempotency key; empty if it never received it. */
    Optional<GatewayRefund> findRefund(String idempotencyKey);

    /** The gateway could not be reached or answered with an error; the call may or may not have landed. */
    class GatewayUnavailableException extends RuntimeException {
        public GatewayUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
