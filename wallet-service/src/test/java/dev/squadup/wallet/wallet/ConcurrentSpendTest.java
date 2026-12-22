package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.ledger.InsufficientFundsException;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.WalletView;

/** Many members paying from one pool at the same moment: no overdraft, no lost or doubled money. */
class ConcurrentSpendTest extends IntegrationTest {

    private static final int THREADS = 32;
    private static final int SPENDS = 400;

    @Test
    void simultaneousSpendsNeverOverdrawAndEveryRupeeIsAccountedFor() throws Exception {
        List<UUID> members = people(5);
        UUID squad = newSquad(members);
        members.forEach(m -> topUp(squad, m, 20_000));

        Outcome outcome = runSpends(squad, members, null);

        WalletView view = wallet.view(squad);
        assertThat(outcome.unexpected).isEmpty();
        assertThat(outcome.succeeded.get()).isPositive();
        assertThat(outcome.rejected.get()).as("some spends must hit the balance limit").isPositive();
        assertThat(view.members()).allMatch(m -> m.availableCents() >= 0);
        assertThat(view.poolCents() + outcome.spentCents.get()).isEqualTo(100_000 * RS);
    }

    @Test
    void closingDuringARushWaitsForInFlightSpendsAndRefundsTheRest() throws Exception {
        List<UUID> members = people(5);
        UUID squad = newSquad(members);
        members.forEach(m -> topUp(squad, m, 20_000));

        Outcome outcome = runSpends(squad, members, () -> wallet.close(squad));

        WalletView view = wallet.view(squad);
        long refunded = wallet.refunds(squad).stream().mapToLong(RefundView::amountCents).sum();
        assertThat(outcome.unexpected).isEmpty();
        assertThat(view.status()).isEqualTo("CLOSED");
        assertThat(view.poolCents()).isZero();
        assertThat(outcome.spentCents.get() + refunded).isEqualTo(100_000 * RS);
    }

    private record Outcome(AtomicLong succeeded, AtomicLong rejected, AtomicLong spentCents,
                           ConcurrentLinkedQueue<Throwable> unexpected) {
    }

    private Outcome runSpends(UUID squad, List<UUID> members, Runnable midway) throws Exception {
        Outcome outcome = new Outcome(new AtomicLong(), new AtomicLong(), new AtomicLong(), new ConcurrentLinkedQueue<>());
        UUID merchant = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(THREADS);
        List<Future<?>> futures = new ArrayList<>();
        for (int i = 0; i < SPENDS; i++) {
            int n = i;
            futures.add(pool.submit(() -> {
                Random random = new Random(n);
                List<UUID> tagged = new ArrayList<>(members);
                Collections.shuffle(tagged, random);
                tagged = tagged.subList(0, 1 + random.nextInt(members.size()));
                long cents = (100 + random.nextInt(4_900)) * RS;
                try {
                    start.await();
                    if (midway != null && n == SPENDS / 2) {
                        midway.run();
                        return;
                    }
                    wallet.spend(squad, tagged.getFirst().toString(), "spend-" + n,
                            new SpendCommand(merchant, cents, SplitMethod.EQUAL, tagged, null, null, null));
                    outcome.succeeded.incrementAndGet();
                    outcome.spentCents.addAndGet(cents);
                } catch (InsufficientFundsException | Conflict expected) {
                    outcome.rejected.incrementAndGet();
                } catch (Throwable t) {
                    outcome.unexpected.add(t);
                }
            }));
        }
        start.countDown();
        for (Future<?> f : futures) {
            f.get(2, TimeUnit.MINUTES);
        }
        pool.shutdown();
        return outcome;
    }
}
