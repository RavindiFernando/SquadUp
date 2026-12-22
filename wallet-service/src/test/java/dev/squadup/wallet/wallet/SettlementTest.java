package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;
import dev.squadup.wallet.wallet.WalletModels.TopupResult;

class SettlementTest extends IntegrationTest {

    @Test
    void refundsGoToTheNewestTopupFirst() {
        List<UUID> squad = people(2);
        UUID me = squad.getFirst();
        UUID id = newSquad(squad);
        topUp(id, me, 10_000, TopupMethod.CARD);
        topUp(id, me, 5_000, TopupMethod.LANKAQR);
        wallet.spend(id, me.toString(), "k", new SpendCommand(UUID.randomUUID(), 8_000 * RS, SplitMethod.EQUAL,
                List.of(me), null, null, null));

        wallet.leave(id, me);

        List<Map<String, Object>> refunds = jdbc.sql("""
                        SELECT t.method, r.amount_cents FROM refunds r JOIN topups t ON t.id = r.topup_id
                        WHERE r.squad_id = :id ORDER BY r.id""")
                .param("id", id).query().listOfRows();
        assertThat(refunds).extracting(r -> r.get("method"), r -> r.get("amount_cents")).containsExactly(
                org.assertj.core.groups.Tuple.tuple("LANKAQR", 5_000 * RS),
                org.assertj.core.groups.Tuple.tuple("CARD", 2_000 * RS));
    }

    @Test
    void aTopupThatLandsAfterCloseIsRefundedStraightAway() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        wallet.close(id);

        TopupResult late = wallet.confirmTopup("pay_late_" + id, id, squad.getFirst(), TopupMethod.BANK_TRANSFER, 3_000 * RS);

        assertThat(late.refundedBecauseClosed()).isTrue();
        assertThat(wallet.view(id).poolCents()).isZero();
        assertThat(wallet.refunds(id)).singleElement().satisfies(r -> assertThat(r.amountCents()).isEqualTo(3_000 * RS));
    }

    @Test
    void aRepeatedWebhookCreditsTheTopupOnce() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);

        TopupResult first = wallet.confirmTopup("pay_dup_" + id, id, squad.getFirst(), TopupMethod.CARD, 1_000 * RS);
        TopupResult again = wallet.confirmTopup("pay_dup_" + id, id, squad.getFirst(), TopupMethod.CARD, 1_000 * RS);

        assertThat(again.replayed()).isTrue();
        assertThat(again.transactionId()).isEqualTo(first.transactionId());
        assertThat(wallet.view(id).poolCents()).isEqualTo(1_000 * RS);
    }

    @Test
    void aFailedRefundPutsTheMoneyBackAndCanBeRefundedAgain() {
        List<UUID> squad = people(2);
        UUID me = squad.getFirst();
        UUID id = newSquad(squad);
        topUp(id, me, 4_000);
        wallet.leave(id, me);
        RefundView refund = wallet.refunds(id).getFirst();

        wallet.failRefund(refund.id());
        wallet.failRefund(refund.id()); // a repeated callback changes nothing

        assertThat(balanceOf(id, me).availableCents()).isEqualTo(4_000 * RS);
        assertThat(jdbc.sql("SELECT refunded_cents FROM topups WHERE id = :id").param("id", refund.topupId())
                .query(Long.class).single()).isZero();
        assertThatThrownBy(() -> wallet.confirmRefund(refund.id())).isInstanceOf(Conflict.class);

        wallet.close(id); // the money goes out again on close, as a new refund
        assertThat(wallet.refunds(id)).hasSize(2).last().satisfies(r -> assertThat(r.amountCents()).isEqualTo(4_000 * RS));
    }

    @Test
    void confirmingARefundTwiceIsHarmless() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        topUp(id, squad.getFirst(), 2_000);
        wallet.close(id);
        long refundId = wallet.refunds(id).getFirst().id();

        wallet.markRefundSent(refundId, "gw_ref_1");
        wallet.confirmRefund(refundId);
        wallet.confirmRefund(refundId);

        assertThat(jdbc.sql("SELECT count(*) FROM ledger_transactions WHERE idempotency_key = :k")
                .param("k", "refund-confirm:" + refundId).query(Long.class).single()).isEqualTo(1);
    }
}
