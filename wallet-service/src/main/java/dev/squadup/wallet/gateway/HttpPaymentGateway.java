package dev.squadup.wallet.gateway;

import java.time.Duration;
import java.util.Optional;

import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * HTTP adapter for the gateway API (the local mock gateway speaks the same API). Short timeouts:
 * a slow gateway turns into {@link GatewayUnavailableException}, and the refund sender resolves it
 * by asking for the refund's status, never by sending a new refund.
 */
@Component
public class HttpPaymentGateway implements PaymentGateway {

    private final RestClient http;
    private final Environment environment;

    public HttpPaymentGateway(RestClient.Builder builder, Environment environment) {
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory();
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.http = builder.requestFactory(factory).build();
        this.environment = environment;
    }

    @Override
    public Payment createPayment(PaymentRequest request) {
        return call(() -> http.post().uri(baseUrl() + "/payments")
                .header("Idempotency-Key", request.idempotencyKey())
                .body(request)
                .retrieve()
                .body(Payment.class));
    }

    @Override
    public GatewayRefund sendRefund(RefundRequest request) {
        return call(() -> http.post().uri(baseUrl() + "/refunds")
                .header("Idempotency-Key", request.idempotencyKey())
                .body(request)
                .retrieve()
                .body(GatewayRefund.class));
    }

    @Override
    public Optional<GatewayRefund> findRefund(String idempotencyKey) {
        try {
            return Optional.ofNullable(http.get().uri(baseUrl() + "/refunds/{key}", idempotencyKey)
                    .retrieve()
                    .body(GatewayRefund.class));
        } catch (HttpClientErrorException e) {
            if (e.getStatusCode() == HttpStatus.NOT_FOUND) {
                return Optional.empty();
            }
            throw new GatewayUnavailableException("Gateway refused the status query", e);
        } catch (RestClientException e) {
            throw new GatewayUnavailableException("Gateway unreachable", e);
        }
    }

    /** Resolved per call: in tests the port is only known once the server has started. */
    private String baseUrl() {
        return environment.getRequiredProperty("squadup.gateway.base-url");
    }

    private static <T> T call(java.util.function.Supplier<T> request) {
        try {
            return request.get();
        } catch (RestClientException e) {
            throw new GatewayUnavailableException("Gateway call failed", e);
        }
    }
}
