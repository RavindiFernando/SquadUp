package dev.squadup.squad;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;

import dev.squadup.squad.auth.AuthService;
import dev.squadup.squad.auth.AuthService.Session;
import dev.squadup.squad.squad.SquadModels.CreateSquad;
import dev.squadup.squad.squad.SquadModels.SquadType;
import dev.squadup.squad.squad.SquadModels.SquadView;
import dev.squadup.squad.squad.SquadService;

@SpringBootTest(properties = "squadup.jobs.enabled=false")
@Import(TestcontainersConfiguration.class)
public abstract class IntegrationTest {

    @Autowired
    protected AuthService auth;
    @Autowired
    protected SquadService squads;
    @Autowired
    protected JdbcClient jdbc;

    protected Session newUser(String name) {
        return auth.signUp(name.toLowerCase() + "-" + UUID.randomUUID() + "@example.com", "correct horse battery", name);
    }

    protected SquadView newSquad(Session lead) {
        return newSquad(lead, null, null);
    }

    protected SquadView newSquad(Session lead, OffsetDateTime topupDeadline, OffsetDateTime closesAt) {
        return squads.create(lead.userId(), new CreateSquad("Ella trip", SquadType.TRIP, topupDeadline, closesAt));
    }

    protected static String inviteToken(SquadView squad) {
        return squad.inviteLink().substring(squad.inviteLink().lastIndexOf('/') + 1);
    }

    /** The squad's outbox events, oldest first: what the Wallet will receive. */
    protected List<Map<String, Object>> outboxEvents(UUID squadId) {
        return jdbc.sql("SELECT event_type, payload::text AS payload FROM outbox WHERE aggregate_id = :id ORDER BY id")
                .param("id", squadId.toString()).query().listOfRows();
    }

    protected List<Object> outboxTypes(UUID squadId) {
        return outboxEvents(squadId).stream().map(r -> r.get("event_type")).toList();
    }
}
