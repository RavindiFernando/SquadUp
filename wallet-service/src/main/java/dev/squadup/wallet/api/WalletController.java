package dev.squadup.wallet.api;

import java.util.List;
import java.util.UUID;

import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import dev.squadup.wallet.ledger.LedgerInvariantChecker;
import dev.squadup.wallet.wallet.TopupService;
import dev.squadup.wallet.wallet.WalletModels;
import dev.squadup.wallet.wallet.TopupService.TopupIntent;
import dev.squadup.wallet.wallet.WalletExceptions.Forbidden;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.SpendResult;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;
import dev.squadup.wallet.wallet.WalletModels.WalletView;
import dev.squadup.wallet.wallet.WalletService;

/**
 * Wallet API for signed-in users (JWT from the Squad service; the caller is the token's subject).
 *
 * <p>Membership changes and closing normally arrive from the Squad service over Kafka; the
 * {@code /admin} endpoints exist for admins and support.
 */
@RestController
@RequestMapping("/api/wallets")
public class WalletController {

    public record OpenWalletRequest(UUID squadId, UUID leadId, List<UUID> members) {
    }

    public record AddMemberRequest(UUID memberId) {
    }

    public record TopupRequest(long amountCents, TopupMethod method) {
    }

    private final WalletService wallet;
    private final TopupService topups;
    private final LedgerInvariantChecker invariants;

    public WalletController(WalletService wallet, TopupService topups, LedgerInvariantChecker invariants) {
        this.wallet = wallet;
        this.topups = topups;
        this.invariants = invariants;
    }

    @GetMapping("/{squadId}")
    public WalletView view(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        requireMemberOrAdmin(squadId, caller);
        return wallet.view(squadId);
    }

    @GetMapping("/{squadId}/refunds")
    public List<RefundView> refunds(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        requireMemberOrAdmin(squadId, caller);
        return wallet.refunds(squadId);
    }

    /** Top-ups, spends and refunds, newest first. */
    @GetMapping("/{squadId}/activity")
    public List<WalletModels.ActivityItem> activity(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        requireMemberOrAdmin(squadId, caller);
        return wallet.activity(squadId);
    }

    /** Starts a top-up for the caller; they finish paying at the returned checkout URL. */
    @PostMapping("/{squadId}/topups")
    @ResponseStatus(HttpStatus.CREATED)
    public TopupIntent topUp(@PathVariable UUID squadId, @RequestBody TopupRequest request, @AuthenticationPrincipal Jwt caller) {
        return topups.start(squadId, userId(caller), request.method(), request.amountCents());
    }

    /** Pays a merchant from the pool. Any active member may spend; each tagged member pays only their share. */
    @PostMapping("/{squadId}/spends")
    public SpendResult spend(@PathVariable UUID squadId, @RequestHeader("Idempotency-Key") String idempotencyKey,
                             @RequestBody SpendCommand command, @AuthenticationPrincipal Jwt caller) {
        return wallet.spend(squadId, caller.getSubject(), idempotencyKey, command);
    }

    // ------------------------------------------------------------ admin

    @PostMapping("/admin")
    @ResponseStatus(HttpStatus.CREATED)
    public WalletView open(@RequestBody OpenWalletRequest request, @AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        wallet.openWallet(request.squadId(), request.members() == null ? List.of() : request.members(), request.leadId());
        return wallet.view(request.squadId());
    }

    @PostMapping("/admin/{squadId}/members")
    public WalletView addMember(@PathVariable UUID squadId, @RequestBody AddMemberRequest request,
                                @AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        wallet.addMember(squadId, request.memberId());
        return wallet.view(squadId);
    }

    @PostMapping("/admin/{squadId}/members/{memberId}/leave")
    public WalletView leave(@PathVariable UUID squadId, @PathVariable UUID memberId, @AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        wallet.leave(squadId, memberId);
        return wallet.view(squadId);
    }

    @PostMapping("/admin/{squadId}/close")
    public WalletView close(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        wallet.close(squadId);
        return wallet.view(squadId);
    }

    /** One squad's money, reconciled from the business tables against the ledger (used by the load tests). */
    @GetMapping("/admin/{squadId}/reconciliation")
    public WalletModels.Reconciliation reconcile(@PathVariable UUID squadId, @AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        return wallet.reconcile(squadId);
    }

    /** The ledger rules across the whole Wallet schema: what the nightly check runs. */
    @GetMapping("/admin/ledger-check")
    public LedgerInvariantChecker.Report ledgerCheck(@AuthenticationPrincipal Jwt caller) {
        requireAdmin(caller);
        return invariants.check();
    }

    private void requireMemberOrAdmin(UUID squadId, Jwt caller) {
        if (!isAdmin(caller) && !wallet.isMember(squadId, userId(caller))) {
            throw new Forbidden("You are not a member of squad " + squadId);
        }
    }

    private static void requireAdmin(Jwt caller) {
        if (!isAdmin(caller)) {
            throw new Forbidden("Admins only");
        }
    }

    private static boolean isAdmin(Jwt caller) {
        List<String> roles = caller.getClaimAsStringList("roles");
        return roles != null && roles.contains("ADMIN");
    }

    private static UUID userId(Jwt caller) {
        return UUID.fromString(caller.getSubject());
    }
}
