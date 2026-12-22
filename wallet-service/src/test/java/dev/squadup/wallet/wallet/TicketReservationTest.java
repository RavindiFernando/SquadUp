package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.ledger.InsufficientFundsException;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;

/** Ticket money reserved at queue join is untouchable by other spends, then captured or released. */
class TicketReservationTest extends IntegrationTest {

    private final UUID organiser = UUID.randomUUID();

    @Test
    void reservedMoneyCannotBeSpentElsewhere() {
        List<UUID> squad = people(4);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 6_000));

        wallet.reserve(id, "saga-" + id, squad, 5_000 * RS, Instant.now().plusSeconds(3600));

        assertThat(balanceOf(id, squad.getFirst()).availableCents()).isEqualTo(1_000 * RS);
        assertThat(balanceOf(id, squad.getFirst()).reservedCents()).isEqualTo(5_000 * RS);
        assertThat(wallet.view(id).poolCents()).isEqualTo(24_000 * RS);

        spend(id, squad, 2_000); // Rs 500 each: fits in the unreserved Rs 1,000
        assertThatThrownBy(() -> spend(id, squad, 8_000)).isInstanceOf(InsufficientFundsException.class);
    }

    @Test
    void fewerSeatsCapturesSomeReservationsAndReleasesTheRest() {
        List<UUID> squad = people(4);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 5_000));
        String saga = "saga-" + id;
        wallet.reserve(id, saga, squad, 5_000 * RS, null);

        long captureTx = wallet.capture(saga, organiser, squad.subList(0, 2));
        wallet.release(saga, null);

        assertThat(wallet.capture(saga, organiser, squad.subList(0, 2))).as("capture is idempotent").isEqualTo(captureTx);
        assertThat(systemBalance("merchant:" + organiser, false)).isEqualTo(10_000 * RS);
        for (UUID seated : squad.subList(0, 2)) {
            assertThat(balanceOf(id, seated).availableCents()).isZero();
            assertThat(balanceOf(id, seated).reservedCents()).isZero();
        }
        for (UUID notSeated : squad.subList(2, 4)) {
            assertThat(balanceOf(id, notSeated).availableCents()).isEqualTo(5_000 * RS);
            assertThat(balanceOf(id, notSeated).reservedCents()).isZero();
        }
    }

    @Test
    void aShortMemberStopsTheSquadFromJoining() {
        List<UUID> squad = people(3);
        UUID id = newSquad(squad);
        topUp(id, squad.get(0), 5_000);
        topUp(id, squad.get(1), 5_000);
        topUp(id, squad.get(2), 3_000);

        assertThatThrownBy(() -> wallet.reserve(id, "saga-" + id, squad, 5_000 * RS, null))
                .isInstanceOfSatisfying(InsufficientFundsException.class,
                        e -> assertThat(e.shortfalls()).singleElement().satisfies(s -> {
                            assertThat(s.memberId()).isEqualTo(squad.get(2));
                            assertThat(s.neededCents()).isEqualTo(2_000 * RS);
                        }));
        assertThat(jdbc.sql("SELECT count(*) FROM reservations WHERE squad_id = :id").param("id", id).query(Long.class).single())
                .isZero();
    }

    @Test
    void leavingReleasesTheMembersReservationBeforeRefunding() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 7_000));
        wallet.reserve(id, "saga-" + id, squad, 5_000 * RS, null);

        wallet.leave(id, squad.get(1));

        assertThat(balanceOf(id, squad.get(1)).reservedCents()).isZero();
        assertThat(balanceOf(id, squad.get(1)).availableCents()).isZero();
        assertThat(wallet.refunds(id)).singleElement().satisfies(r -> assertThat(r.amountCents()).isEqualTo(7_000 * RS));
    }

    private void spend(UUID id, List<UUID> members, long rupees) {
        wallet.spend(id, members.getFirst().toString(), UUID.randomUUID().toString(),
                new SpendCommand(UUID.randomUUID(), rupees * RS, SplitMethod.EQUAL, members, null, null, null));
    }
}
