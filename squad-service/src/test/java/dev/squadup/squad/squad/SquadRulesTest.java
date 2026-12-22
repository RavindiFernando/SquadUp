package dev.squadup.squad.squad;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import dev.squadup.squad.IntegrationTest;
import dev.squadup.squad.SquadExceptions.Conflict;
import dev.squadup.squad.SquadExceptions.Forbidden;
import dev.squadup.squad.auth.AuthService.Session;
import dev.squadup.squad.squad.SquadModels.SquadView;

class SquadRulesTest extends IntegrationTest {

    @Test
    void everyMembershipChangeBecomesAnEventForTheWallet() {
        Session lead = newUser("Amaya");
        Session kasun = newUser("Kasun");
        Session sahan = newUser("Sahan");
        SquadView squad = newSquad(lead);

        squads.join(inviteToken(squad), kasun.userId());
        squads.join(inviteToken(squad), sahan.userId());
        squads.join(inviteToken(squad), sahan.userId()); // a second tap on the link changes nothing
        squads.leave(squad.id(), kasun.userId());
        squads.remove(squad.id(), lead.userId(), sahan.userId());
        squads.close(squad.id(), lead.userId());

        assertThat(outboxTypes(squad.id())).containsExactly(
                "SquadCreated", "MemberJoined", "MemberJoined", "MemberLeft", "MemberRemoved", "SquadClosing");
    }

    @Test
    void aSquadNeverGoesOverTwentyMembersEvenWithSimultaneousJoins() throws Exception {
        Session lead = newUser("Lead");
        SquadView squad = newSquad(lead);
        List<Session> friends = new ArrayList<>();
        for (int i = 0; i < 30; i++) {
            friends.add(newUser("Friend" + i));
        }

        AtomicInteger full = new AtomicInteger();
        ExecutorService pool = Executors.newFixedThreadPool(10);
        List<Future<?>> joins = new ArrayList<>();
        for (Session friend : friends) {
            joins.add(pool.submit(() -> {
                try {
                    squads.join(inviteToken(squad), friend.userId());
                } catch (Conflict e) {
                    full.incrementAndGet();
                }
            }));
        }
        for (Future<?> join : joins) {
            join.get();
        }
        pool.shutdown();

        assertThat(squads.view(squad.id(), lead.userId()).members()).hasSize(20);
        assertThat(full.get()).isEqualTo(11);
    }

    @Test
    void onlyTheLeadRemovesOrClosesAndTheLeadCannotLeave() {
        Session lead = newUser("Lead");
        Session member = newUser("Member");
        SquadView squad = newSquad(lead);
        squads.join(inviteToken(squad), member.userId());

        assertThatThrownBy(() -> squads.close(squad.id(), member.userId())).isInstanceOf(Forbidden.class);
        assertThatThrownBy(() -> squads.remove(squad.id(), member.userId(), lead.userId())).isInstanceOf(Forbidden.class);
        assertThatThrownBy(() -> squads.leave(squad.id(), lead.userId())).isInstanceOf(Conflict.class);
    }

    @Test
    void someoneWhoLeftCannotRejoin() {
        Session lead = newUser("Lead");
        Session member = newUser("Member");
        SquadView squad = newSquad(lead);
        squads.join(inviteToken(squad), member.userId());
        squads.leave(squad.id(), member.userId());

        assertThatThrownBy(() -> squads.join(inviteToken(squad), member.userId())).isInstanceOf(Conflict.class);
    }

    @Test
    void plansCloseOnTheirEndDateAndUnfundedMembersAreFlagged() {
        Session lead = newUser("Lead");
        Session late = newUser("Late");
        Session paid = newUser("Paid");
        OffsetDateTime now = OffsetDateTime.now();
        SquadView soon = newSquad(lead, now.plusHours(2), now.plusDays(3));
        SquadView passed = newSquad(lead, now.minusMinutes(1), now.plusDays(3));
        SquadView ended = newSquad(lead, now.minusDays(2), now.minusMinutes(1));
        for (SquadView s : List.of(soon, passed)) {
            squads.join(inviteToken(s), late.userId());
            squads.join(inviteToken(s), paid.userId());
            squads.recordTopup(s.id(), paid.userId(), 2_000_000);
            squads.recordTopup(s.id(), lead.userId(), 2_000_000);
        }

        squads.closeDuePlans();
        squads.sendDeadlineNotices(Duration.ofHours(24));
        squads.sendDeadlineNotices(Duration.ofHours(24)); // notices go out once

        assertThat(squads.view(ended.id(), lead.userId()).status()).isEqualTo("CLOSING");
        assertThat(outboxTypes(soon.id())).containsOnlyOnce("TopUpReminder").doesNotContain("TopUpDeadlinePassed");
        assertThat(outboxTypes(passed.id())).containsOnlyOnce("TopUpDeadlinePassed");
        assertThat(outboxEvents(passed.id()).getLast().get("payload").toString())
                .contains(late.userId().toString()).doesNotContain(paid.userId().toString());
        assertThat(squads.view(passed.id(), lead.userId()).members())
                .filteredOn(m -> m.userId().equals(late.userId())).singleElement()
                .satisfies(m -> assertThat(m.funded()).isFalse());
    }
}
