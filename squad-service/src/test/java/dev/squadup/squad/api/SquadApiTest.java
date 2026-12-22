package dev.squadup.squad.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import dev.squadup.squad.IntegrationTest;
import dev.squadup.squad.auth.AuthService.Session;
import dev.squadup.squad.squad.SquadModels.SquadView;
import tools.jackson.databind.json.JsonMapper;

@AutoConfigureMockMvc
class SquadApiTest extends IntegrationTest {

    @Autowired
    MockMvc mvc;
    @Autowired
    JsonMapper json;

    @Test
    void signUpAndSignInReturnATokenThatOpensTheApi() throws Exception {
        String email = "amaya-" + UUID.randomUUID() + "@example.com";
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"long enough pw","displayName":"Amaya"}""".formatted(email)))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.token").isNotEmpty());

        String body = mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"long enough pw"}""".formatted(email.toUpperCase())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        String token = json.readTree(body).get("token").stringValue();

        mvc.perform(post("/api/squads").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Concert","type":"EVENT"}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.inviteLink").isNotEmpty())
                .andExpect(jsonPath("$.members[0].role").value("LEAD"));
    }

    @Test
    void wrongPasswordsDuplicateEmailsAndMissingTokensAreRefused() throws Exception {
        String email = "kasun-" + UUID.randomUUID() + "@example.com";
        auth.signUp(email, "long enough pw", "Kasun");

        mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"wrong password"}""".formatted(email)))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/signup").contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"email":"%s","password":"long enough pw","displayName":"Kasun"}""".formatted(email)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/squads/{id}", UUID.randomUUID())).andExpect(status().isUnauthorized());
    }

    @Test
    void aFriendJoinsByInviteLinkAndOnlyMembersSeeTheSquad() throws Exception {
        Session lead = newUser("Nethmi");
        Session friend = newUser("Dilan");
        Session stranger = newUser("Stranger");
        SquadView squad = newSquad(lead);

        mvc.perform(post("/api/squads/join/{token}", inviteToken(squad)).header("Authorization", bearer(friend)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.members.length()").value(2))
                .andExpect(jsonPath("$.inviteLink").doesNotExist());
        mvc.perform(get("/api/squads/{id}", squad.id()).header("Authorization", bearer(stranger)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/squads/{id}/members/{m}/remove", squad.id(), lead.userId()).header("Authorization", bearer(friend)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/squads/{id}/close", squad.id()).header("Authorization", bearer(lead)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSING"));
        mvc.perform(post("/api/squads/join/{token}", inviteToken(squad)).header("Authorization", bearer(stranger)))
                .andExpect(status().isConflict()); // the link stops working once the plan is closing
    }

    @Test
    void theHomeScreenListsMySquadsAndAnInviteShowsWhatIAmJoining() throws Exception {
        Session lead = newUser("Amaya");
        Session friend = newUser("Kasun");
        SquadView trip = newSquad(lead);
        SquadView gift = squads.create(lead.userId(),
                new dev.squadup.squad.squad.SquadModels.CreateSquad("Gift for Sahan", dev.squadup.squad.squad.SquadModels.SquadType.GIFT,
                        null, null));

        mvc.perform(get("/api/squads/invites/{token}", inviteToken(trip)).header("Authorization", bearer(friend)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Ella trip"))
                .andExpect(jsonPath("$.leadName").value("Amaya"))
                .andExpect(jsonPath("$.memberCount").value(1))
                .andExpect(jsonPath("$.maxMembers").value(20))
                .andExpect(jsonPath("$.alreadyMember").value(false));
        mvc.perform(get("/api/squads/invites/{token}", "not-a-real-token").header("Authorization", bearer(friend)))
                .andExpect(status().isNotFound());

        squads.join(inviteToken(trip), friend.userId());

        mvc.perform(get("/api/squads").header("Authorization", bearer(lead)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].id").value(gift.id().toString()))
                .andExpect(jsonPath("$[1].memberCount").value(2))
                .andExpect(jsonPath("$[1].role").value("LEAD"));
        mvc.perform(get("/api/squads").header("Authorization", bearer(friend)))
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].role").value("MEMBER"))
                .andExpect(jsonPath("$[0].active").value(true));
        mvc.perform(get("/api/squads/invites/{token}", inviteToken(trip)).header("Authorization", bearer(friend)))
                .andExpect(jsonPath("$.alreadyMember").value(true));
    }

    private static String bearer(Session session) {
        return "Bearer " + session.token();
    }
}
