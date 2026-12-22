package dev.squadup.squad.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import dev.squadup.squad.auth.AuthService;
import dev.squadup.squad.auth.AuthService.Session;
import dev.squadup.squad.squad.SquadModels.CreateSquad;
import dev.squadup.squad.squad.SquadModels.InvitePreview;
import dev.squadup.squad.squad.SquadModels.SquadSummary;
import dev.squadup.squad.squad.SquadModels.SquadView;
import dev.squadup.squad.squad.SquadService;

@RestController
@RequestMapping("/api")
public class SquadController {

    public record SignUpRequest(String email, String password, String displayName) {
    }

    public record SignInRequest(String email, String password) {
    }

    private final AuthService auth;
    private final SquadService squads;

    public SquadController(AuthService auth, SquadService squads) {
        this.auth = auth;
        this.squads = squads;
    }

    @PostMapping("/auth/signup")
    @ResponseStatus(HttpStatus.CREATED)
    public Session signUp(@RequestBody SignUpRequest request) {
        return auth.signUp(request.email(), request.password(), request.displayName());
    }

    @PostMapping("/auth/login")
    public Session signIn(@RequestBody SignInRequest request) {
        return auth.signIn(request.email(), request.password());
    }

    @GetMapping("/squads")
    public List<SquadSummary> mine(@AuthenticationPrincipal Jwt caller) {
        return squads.mine(userId(caller));
    }

    @GetMapping("/squads/invites/{inviteToken}")
    public InvitePreview preview(@PathVariable String inviteToken, @AuthenticationPrincipal Jwt caller) {
        return squads.preview(inviteToken, userId(caller));
    }

    @PostMapping("/squads")
    @ResponseStatus(HttpStatus.CREATED)
    public SquadView create(@RequestBody CreateSquad request, @AuthenticationPrincipal Jwt caller) {
        return squads.create(userId(caller), request);
    }

    @GetMapping("/squads/{squadId}")
    public SquadView view(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        return squads.view(squadId, userId(caller));
    }

    @PostMapping("/squads/join/{inviteToken}")
    public SquadView join(@PathVariable String inviteToken, @AuthenticationPrincipal Jwt caller) {
        return squads.join(inviteToken, userId(caller));
    }

    @PostMapping("/squads/{squadId}/leave")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        squads.leave(squadId, userId(caller));
    }

    @PostMapping("/squads/{squadId}/members/{memberId}/remove")
    public SquadView remove(@PathVariable UUID squadId, @PathVariable UUID memberId, @AuthenticationPrincipal Jwt caller) {
        squads.remove(squadId, userId(caller), memberId);
        return squads.view(squadId, userId(caller));
    }

    @PostMapping("/squads/{squadId}/close")
    public SquadView close(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        squads.close(squadId, userId(caller));
        return squads.view(squadId, userId(caller));
    }

    private static UUID userId(Jwt caller) {
        return UUID.fromString(caller.getSubject());
    }
}
