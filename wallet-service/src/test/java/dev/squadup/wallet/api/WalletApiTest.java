package dev.squadup.wallet.api;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.gateway.WebhookSignature;

@AutoConfigureMockMvc
class WalletApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    WebhookSignature signature;

    @Test
    void theApiNeedsAValidToken() throws Exception {
        UUID id = newSquad(people(1));

        mvc.perform(get("/api/wallets/{id}", id)).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/wallets/{id}", id).header("Authorization", "Bearer not-a-jwt")).andExpect(status().isUnauthorized());
    }

    @Test
    void onlyMembersAndAdminsCanSeeAWallet() throws Exception {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);

        mvc.perform(get("/api/wallets/{id}", id).header("Authorization", bearer(squad.get(1))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.members.length()").value(2));
        mvc.perform(get("/api/wallets/{id}", id).header("Authorization", bearer(UUID.randomUUID())))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/wallets/{id}", id).header("Authorization", "Bearer " + token(UUID.randomUUID(), "ADMIN")))
                .andExpect(status().isOk());
    }

    @Test
    void adminEndpointsAreForAdminsOnly() throws Exception {
        UUID squadId = UUID.randomUUID();
        UUID lead = UUID.randomUUID();
        String body = """
                {"squadId":"%s","leadId":"%s","members":["%s"]}""".formatted(squadId, lead, lead);

        mvc.perform(post("/api/wallets/admin").header("Authorization", bearer(lead))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/wallets/admin").header("Authorization", "Bearer " + token(UUID.randomUUID(), "ADMIN"))
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated());
    }

    @Test
    void unsignedOrWronglySignedWebhooksCreditNothing() throws Exception {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        String body = topupEvent("pay_" + id, id, squad.getFirst(), 5_000 * RS);

        mvc.perform(post("/api/gateway/webhooks").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/gateway/webhooks").contentType(MediaType.APPLICATION_JSON).content(body)
                        .header(GatewayWebhookController.SIGNATURE_HEADER, signature.sign(body + " ")))
                .andExpect(status().isUnauthorized());

        assertThat(wallet.view(id).poolCents()).isZero();
    }

    @Test
    void aSignedWebhookCreditsOnceEvenIfDeliveredTwice() throws Exception {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        String body = topupEvent("pay_" + id, id, squad.getFirst(), 5_000 * RS);

        for (int delivery = 0; delivery < 2; delivery++) {
            mvc.perform(post("/api/gateway/webhooks").contentType(MediaType.APPLICATION_JSON).content(body)
                            .header(GatewayWebhookController.SIGNATURE_HEADER, signature.sign(body)))
                    .andExpect(status().isNoContent());
        }

        assertThat(wallet.view(id).poolCents()).isEqualTo(5_000 * RS);
    }

    @Test
    void aSpendThatSomeoneCannotCoverReturns422WithTheShortfall() throws Exception {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        topUp(id, squad.get(0), 5_000);
        topUp(id, squad.get(1), 1_000);
        String spend = """
                {"merchantId":"%s","totalCents":%d,"method":"EQUAL","members":["%s","%s"]}"""
                .formatted(UUID.randomUUID(), 4_000 * RS, squad.get(0), squad.get(1));

        mvc.perform(post("/api/wallets/{id}/spends", id).contentType(MediaType.APPLICATION_JSON).content(spend)
                        .header("Authorization", bearer(squad.get(0))).header("Idempotency-Key", "k1"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.shortfalls[0].memberId").value(squad.get(1).toString()))
                .andExpect(jsonPath("$.shortfalls[0].neededCents").value(1_000 * RS));
    }

    private String bearer(UUID user) {
        return "Bearer " + token(user);
    }

    private static String topupEvent(String paymentId, UUID squadId, UUID memberId, long cents) {
        return """
                {"type":"topup.succeeded","paymentId":"%s","squadId":"%s","memberId":"%s","method":"CARD","amountCents":%d}"""
                .formatted(paymentId, squadId, memberId, cents);
    }
}
