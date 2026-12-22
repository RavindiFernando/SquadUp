package dev.squadup.wallet.wallet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.UUID;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.IntegrationTest;
import dev.squadup.wallet.ledger.InsufficientFundsException;
import dev.squadup.wallet.ledger.InsufficientFundsException.Shortfall;
import dev.squadup.wallet.split.SplitMethod;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletExceptions.NotFound;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.SpendResult;

class SpendRulesTest extends IntegrationTest {

    private final UUID merchant = UUID.randomUUID();

    @Test
    void aSpendFailsWholeIfAnyTaggedMemberIsShortAndNamesThem() {
        List<UUID> squad = people(5);
        UUID kasun = squad.get(1);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, m.equals(kasun) ? 4_000 : 20_000));

        assertThatThrownBy(() -> spendEqual(id, squad.getFirst(), "k1", 25_000, squad))
                .isInstanceOfSatisfying(InsufficientFundsException.class, e -> {
                    assertThat(e.shortfalls()).extracting(Shortfall::memberId, Shortfall::neededCents)
                            .containsExactly(org.assertj.core.groups.Tuple.tuple(kasun, 1_000 * RS));
                    assertThat(e.getMessage()).contains("needs Rs 1,000 more");
                });

        assertThat(wallet.view(id).poolCents()).isEqualTo(84_000 * RS);
        assertThat(jdbc.sql("SELECT count(*) FROM spends WHERE squad_id = :id").param("id", id).query(Long.class).single())
                .isZero();
    }

    @Test
    void aRetriedRequestWithTheSameKeyIsChargedOnce() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 10_000));

        SpendResult first = spendEqual(id, squad.getFirst(), "retry-me", 3_000, squad);
        SpendResult again = spendEqual(id, squad.getFirst(), "retry-me", 3_000, squad);

        assertThat(again.transactionId()).isEqualTo(first.transactionId());
        assertThat(again.replayed()).isTrue();
        assertThat(again.shares()).isEqualTo(first.shares());
        assertThat(wallet.view(id).poolCents()).isEqualTo(17_000 * RS);
    }

    @Test
    void aKeyReusedForADifferentRequestIsRefused() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 10_000));
        spendEqual(id, squad.getFirst(), "same-key", 3_000, squad);

        assertThatThrownBy(() -> spendEqual(id, squad.getFirst(), "same-key", 4_000, squad)).isInstanceOf(Conflict.class);
    }

    @Test
    void theSameKeyFromAnotherCallerIsAnotherRequest() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 10_000));

        spendEqual(id, squad.get(0), "shared-key", 1_000, squad);
        SpendResult other = spendEqual(id, squad.get(1), "shared-key", 1_000, squad);

        assertThat(other.replayed()).isFalse();
        assertThat(wallet.view(id).poolCents()).isEqualTo(18_000 * RS);
    }

    @Test
    void membersWhoLeftCannotBeChargedAndOutsidersCannotSpend() {
        List<UUID> squad = people(3);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 10_000));
        wallet.leave(id, squad.get(2));

        assertThatThrownBy(() -> spendEqual(id, squad.getFirst(), "k", 3_000, squad)).isInstanceOf(Conflict.class);
        assertThatThrownBy(() -> spendEqual(id, UUID.randomUUID(), "k", 3_000, squad.subList(0, 2)))
                .isInstanceOf(NotFound.class);
    }

    @Test
    void aClosedWalletRefusesSpends() {
        List<UUID> squad = people(2);
        UUID id = newSquad(squad);
        squad.forEach(m -> topUp(id, m, 10_000));
        wallet.close(id);

        assertThatThrownBy(() -> spendEqual(id, squad.getFirst(), "k", 1_000, squad)).isInstanceOf(Conflict.class);
    }

    private SpendResult spendEqual(UUID squadId, UUID caller, String key, long rupees, List<UUID> members) {
        return wallet.spend(squadId, caller.toString(), key,
                new SpendCommand(merchant, rupees * RS, SplitMethod.EQUAL, members, null, null, null));
    }
}
