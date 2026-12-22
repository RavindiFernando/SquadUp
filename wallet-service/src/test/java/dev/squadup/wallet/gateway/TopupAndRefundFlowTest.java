package dev.squadup.wallet.gateway;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.wallet.TopupService;
import dev.squadup.wallet.wallet.TopupService.TopupCapExceeded;
import dev.squadup.wallet.wallet.TopupService.TopupIntent;
import dev.squadup.wallet.wallet.WalletModels.RefundState;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;

/**
 * The real HTTP path: the member starts a top-up through the API, pays at the mock gateway, and the
 * gateway's signed webhook credits them. On close, the refund sender sends refunds to the mock
 * gateway, which settles them by webhook.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"squadup.jobs.enabled=false", "squadup.mock-gateway.settle-delay=100ms"})
class TopupAndRefundFlowTest extends IntegrationTest {

    @Value("${local.server.port}")
    int port;
    @Autowired
    TopupService topups;
    @Autowired
    RefundSender refundSender;

    @Test
    void aMemberTopsUpThroughTheGatewayAndIsCreditedOnce() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        UUID me = squad.getFirst();

        TopupIntent intent = api().post().uri("/api/wallets/{id}/topups", id)
                .header("Authorization", "Bearer " + token(me))
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("amountCents", 12_000 * RS, "method", "LANKAQR"))
                .retrieve().body(TopupIntent.class);
        assertThat(intent.paymentId()).startsWith("pay_");
        assertThat(balanceOf(id, me).availableCents()).as("nothing credited before payment").isZero();

        payAtGateway(intent.paymentId());
        payAtGateway(intent.paymentId()); // the gateway re-delivers the webhook

        assertThat(balanceOf(id, me).availableCents()).isEqualTo(12_000 * RS);
        assertThat(jdbc.sql("SELECT status FROM topup_intents WHERE id = :id").param("id", intent.intentId())
                .query(String.class).single()).isEqualTo("SUCCEEDED");
    }

    @Test
    void topUpsAreCappedPerMemberIncludingPendingOnes() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        UUID me = squad.getFirst();

        payAtGateway(topups.start(id, me, TopupMethod.CARD, 150_000 * RS).paymentId());
        topups.start(id, me, TopupMethod.CARD, 40_000 * RS); // pending, not yet paid

        assertThatThrownBy(() -> topups.start(id, me, TopupMethod.CARD, 20_000 * RS))
                .isInstanceOf(TopupCapExceeded.class).hasMessageContaining("Rs 10,000 more");
        topups.start(id, squad.get(1), TopupMethod.CARD, 200_000 * RS); // the cap is per member
    }

    @Test
    void closingRefundsEveryoneThroughTheGateway() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        payAtGateway(topups.start(id, squad.get(0), TopupMethod.CARD, 3_000 * RS).paymentId());
        payAtGateway(topups.start(id, squad.get(1), TopupMethod.LANKAQR, 5_000 * RS).paymentId());

        wallet.close(id);
        refundSender.processDue();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(wallet.refunds(id)).hasSize(2).allMatch(r -> r.state() == RefundState.CONFIRMED));
    }

    @Test
    void aRefundTheGatewayRejectsGoesBackToTheMember() {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        UUID me = squad.getFirst();
        // The mock gateway fails refunds whose amount ends in 13 cents.
        payAtGateway(topups.start(id, me, TopupMethod.CARD, 2_000 * RS + 13).paymentId());

        wallet.leave(id, me);
        refundSender.processDue();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(wallet.refunds(id)).singleElement().satisfies(r -> assertThat(r.state()).isEqualTo(RefundState.FAILED)));
        assertThat(balanceOf(id, me).availableCents()).isEqualTo(2_000 * RS + 13);
    }

    private void payAtGateway(String paymentId) {
        api().post().uri("/mock-gateway/payments/{id}/pay", paymentId).retrieve().toBodilessEntity();
    }

    private RestClient api() {
        return RestClient.create("http://localhost:" + port);
    }
}
