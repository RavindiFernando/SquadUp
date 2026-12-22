package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import dev.squadup.wallet.IntegrationTest;

class HousekeepingJobTest extends IntegrationTest {

    @Autowired
    HousekeepingJob housekeeping;

    @Test
    void expiredReservationsAreReleasedAndLiveOnesKept() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 5_000));
        wallet.reserve(id, "expired-" + id, List.of(squad.get(0)), 4_000 * RS, Instant.now().minusSeconds(1));
        wallet.reserve(id, "live-" + id, List.of(squad.get(1)), 4_000 * RS, Instant.now().plusSeconds(600));

        housekeeping.run();

        assertThat(balanceOf(id, squad.get(0)).reservedCents()).isZero();
        assertThat(balanceOf(id, squad.get(0)).availableCents()).isEqualTo(5_000 * RS);
        assertThat(balanceOf(id, squad.get(1)).reservedCents()).isEqualTo(4_000 * RS);
    }

    @Test
    void abandonedTopupIntentsExpire() {
        List<UUID> squad = people(1);
        UUID id = newSquad(squad);
        long intent = jdbc.sql("""
                        INSERT INTO topup_intents (squad_id, member_id, method, amount_cents, expires_at)
                        VALUES (:squad, :member, 'CARD', 100, now() - interval '1 minute') RETURNING id""")
                .param("squad", id).param("member", squad.getFirst()).query(Long.class).single();

        housekeeping.run();

        assertThat(jdbc.sql("SELECT status FROM topup_intents WHERE id = :id").param("id", intent).query(String.class).single())
                .isEqualTo("EXPIRED");
    }
}
