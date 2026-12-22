package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletModels.MemberBalance;
import dev.squadup.wallet.wallet.WalletModels.RefundState;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.WalletView;

/** The worked example from the design doc, end to end: refunds must be exactly Rs 1,000 and Rs 7,000. */
class EllaTripTest extends IntegrationTest {

    private final UUID amaya = UUID.randomUUID();
    private final UUID kasun = UUID.randomUUID();
    private final UUID nethmi = UUID.randomUUID();
    private final UUID dilan = UUID.randomUUID();
    private final UUID sahan = UUID.randomUUID();
    private final List<UUID> everyone = List.of(amaya, kasun, nethmi, dilan, sahan);

    private final UUID villa = UUID.randomUUID();
    private final UUID safari = UUID.randomUUID();
    private final UUID restaurant = UUID.randomUUID();

    @Test
    void ellaTripSettlesToExactPerPersonRefunds() {
        UUID ella = newSquad(everyone);
        long clearingBefore = systemBalance("gateway_clearing", true);
        long pendingBefore = systemBalance("refunds_pending", false);

        everyone.forEach(friend -> topUp(ella, friend, 20_000));
        assertThat(wallet.view(ella).poolCents()).isEqualTo(100_000 * RS);

        pay(ella, villa, 50_000, everyone);
        pay(ella, safari, 18_000, List.of(amaya, kasun, nethmi));
        pay(ella, restaurant, 15_000, everyone);

        WalletView beforeClose = wallet.view(ella);
        assertThat(beforeClose.poolCents()).isEqualTo(17_000 * RS);
        assertThat(available(beforeClose)).containsExactlyInAnyOrderEntriesOf(Map.of(
                amaya, 1_000 * RS, kasun, 1_000 * RS, nethmi, 1_000 * RS, dilan, 7_000 * RS, sahan, 7_000 * RS));

        wallet.close(ella);

        WalletView closed = wallet.view(ella);
        assertThat(closed.status()).isEqualTo("CLOSED");
        assertThat(closed.poolCents()).isZero();
        List<RefundView> refunds = wallet.refunds(ella);
        assertThat(refunds.stream().collect(Collectors.toMap(RefundView::memberId, RefundView::amountCents)))
                .containsExactlyInAnyOrderEntriesOf(Map.of(
                        amaya, 1_000 * RS, kasun, 1_000 * RS, nethmi, 1_000 * RS, dilan, 7_000 * RS, sahan, 7_000 * RS));
        assertThat(refunds).allMatch(r -> r.state() == RefundState.REQUESTED);
        assertThat(systemBalance("refunds_pending", false) - pendingBefore).isEqualTo(17_000 * RS);

        refunds.forEach(r -> wallet.confirmRefund(r.id()));

        assertThat(systemBalance("refunds_pending", false) - pendingBefore).isZero();
        assertThat(systemBalance("gateway_clearing", true) - clearingBefore).isEqualTo(83_000 * RS);
        assertThat(systemBalance("merchant:" + villa, false)).isEqualTo(50_000 * RS);
        assertThat(systemBalance("merchant:" + safari, false)).isEqualTo(18_000 * RS);
        assertThat(systemBalance("merchant:" + restaurant, false)).isEqualTo(15_000 * RS);
    }

    private void pay(UUID squad, UUID merchant, long rupees, List<UUID> forWhom) {
        wallet.spend(squad, forWhom.getFirst().toString(), UUID.randomUUID().toString(),
                new SpendCommand(merchant, rupees * RS, SplitMethod.EQUAL, forWhom, null, null, null));
    }

    private static Map<UUID, Long> available(WalletView view) {
        return view.members().stream().collect(Collectors.toMap(MemberBalance::memberId, MemberBalance::availableCents));
    }
}
