package dev.squadup.wallet.ledger;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;

/**
 * Random sequences of top-ups, spends, ticket reservations, captures, releases and leaves against
 * the real database. After every step the ledger rules hold and every rupee topped up is either
 * still in the pool, paid to a merchant, or on its way back to a member.
 */
class RandomLedgerSequenceTest extends IntegrationTest {

    private static final int STEPS = 120;

    @ParameterizedTest(name = "seed {0}")
    @ValueSource(longs = {1, 2, 3, 4, 5})
    void ledgerRulesHoldAfterEveryStep(long seed) {
        Random random = new Random(seed);
        List<UUID> active = new ArrayList<>(people(2 + random.nextInt(8)));
        UUID squad = newSquad(active);
        UUID merchant = UUID.randomUUID();
        long toppedUp = 0;
        long paidOut = 0;
        List<String> openSagas = new ArrayList<>();

        for (int step = 0; step < STEPS; step++) {
            int op = random.nextInt(100);
            try {
                if (op < 35) {
                    long cents = (1 + random.nextInt(30_000)) * RS;
                    wallet.confirmTopup("pay_" + seed + "_" + step + "_" + squad, squad, pick(active, random),
                            TopupMethod.values()[random.nextInt(3)], cents);
                    toppedUp += cents;
                } else if (op < 75) {
                    List<UUID> tagged = subset(active, random);
                    long cents = 1 + random.nextInt(4_000_000);
                    wallet.spend(squad, tagged.getFirst().toString(), "s" + step,
                            new SpendCommand(merchant, cents, SplitMethod.EQUAL, tagged, null, null, null));
                    paidOut += cents;
                } else if (op < 85) {
                    String saga = "saga-" + squad + "-" + step;
                    wallet.reserve(squad, saga, subset(active, random), (1 + random.nextInt(8_000)) * RS, null);
                    openSagas.add(saga);
                } else if (op < 93 && !openSagas.isEmpty()) {
                    String saga = openSagas.remove(random.nextInt(openSagas.size()));
                    List<UUID> holders = jdbc.sql("SELECT member_id FROM reservations WHERE saga_id = :s AND status = 'ACTIVE'")
                            .param("s", saga).query(UUID.class).list();
                    if (!holders.isEmpty() && random.nextBoolean()) {
                        paidOut += jdbc.sql("SELECT sum(amount_cents) FROM reservations WHERE saga_id = :s AND status = 'ACTIVE'")
                                .param("s", saga).query(Long.class).single();
                        wallet.capture(saga, merchant, holders);
                    } else {
                        wallet.release(saga, null);
                    }
                } else if (active.size() > 2) {
                    wallet.leave(squad, active.remove(random.nextInt(active.size())));
                }
            } catch (InsufficientFundsException | Conflict expected) {
                // A refused step must leave no trace; the checks below prove it.
            }
            assertRulesHold(squad, toppedUp, paidOut, step);
        }

        wallet.close(squad);
        assertRulesHold(squad, toppedUp, paidOut, STEPS);
        assertThat(wallet.view(squad).poolCents()).isZero();
    }

    private void assertRulesHold(UUID squad, long toppedUp, long paidOut, int step) {
        LedgerInvariantChecker.Report report = invariants.check();
        assertThat(report.healthy()).as("step %d: %s", step, report).isTrue();
        long pool = wallet.view(squad).poolCents();
        long refunded = wallet.refunds(squad).stream().mapToLong(RefundView::amountCents).sum();
        assertThat(pool + paidOut + refunded).as("step %d: money conservation", step).isEqualTo(toppedUp);
        assertThat(wallet.reconcile(squad).balanced()).as("step %d: %s", step, wallet.reconcile(squad)).isTrue();
    }

    private static UUID pick(List<UUID> members, Random random) {
        return members.get(random.nextInt(members.size()));
    }

    private static List<UUID> subset(List<UUID> members, Random random) {
        List<UUID> shuffled = new ArrayList<>(members);
        Collections.shuffle(shuffled, random);
        return shuffled.subList(0, 1 + random.nextInt(shuffled.size()));
    }
}
