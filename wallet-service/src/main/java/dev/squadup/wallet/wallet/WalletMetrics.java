package dev.squadup.wallet.wallet;

import java.util.List;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

import dev.squadup.platform.observability.AfterCommit;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;

/**
 * The Wallet's business metrics, on top of the per-event counts from the outbox
 * ({@code squadup.events.written}):
 * <ul>
 *   <li>{@code squadup.money.moved} (cents), tagged flow = topup, spend or refund, counted on commit</li>
 *   <li>{@code squadup.idempotent.replays}: repeats answered with the first result, tagged by operation</li>
 *   <li>{@code squadup.refunds.open}: refunds still waiting on the gateway, tagged state = REQUESTED or SENT</li>
 * </ul>
 */
@Component
public class WalletMetrics {

    private final MeterRegistry registry;

    public WalletMetrics(MeterRegistry registry, JdbcClient jdbc) {
        this.registry = registry;
        for (String state : List.of("REQUESTED", "SENT")) {
            Gauge.builder("squadup.refunds.open", () -> jdbc.sql("SELECT count(*) FROM refunds WHERE state = :state")
                            .param("state", state).query(Long.class).single())
                    .description("Refunds waiting on the gateway").tag("state", state).register(registry);
        }
        // Registered at zero so the first increment after a restart shows up in rates.
        List.of("topup", "spend", "refund").forEach(flow -> moneyMovedCounter(flow));
        List.of("topup", "spend").forEach(operation -> replaysCounter(operation));
    }

    void moneyMoved(String flow, long cents) {
        AfterCommit.run(() -> moneyMovedCounter(flow).increment(cents));
    }

    void replayed(String operation) {
        replaysCounter(operation).increment();
    }

    private Counter moneyMovedCounter(String flow) {
        return Counter.builder("squadup.money.moved").description("Money moved through the ledger")
                .baseUnit("cents").tag("flow", flow).register(registry);
    }

    private Counter replaysCounter(String operation) {
        return Counter.builder("squadup.idempotent.replays").description("Repeated requests answered with the first result")
                .tag("operation", operation).register(registry);
    }
}
