package dev.squadup.squad.squad;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class SquadModels {

    private SquadModels() {
    }

    public enum SquadType { TRIP, EVENT, HOUSE, GIFT }

    public record CreateSquad(String name, SquadType type, OffsetDateTime topupDeadline, OffsetDateTime closesAt) {
    }

    /** {@code funded} means the member has topped up at least once (from the Wallet's TopupCredited events). */
    public record Member(UUID userId, String displayName, String role, boolean active, long toppedUpCents, boolean funded) {
    }

    /** A squad on the caller's home screen: their role in it, and whether they are still a member. */
    public record SquadSummary(UUID id, String name, SquadType type, String status, String role, boolean active,
                               int memberCount, OffsetDateTime createdAt) {
    }

    /** What an invite link shows before joining. */
    public record InvitePreview(String name, SquadType type, String leadName, String status, int memberCount, int maxMembers,
                                boolean alreadyMember) {
    }

    /** {@code inviteLink} is shown to the lead only. */
    public record SquadView(UUID id, String name, SquadType type, UUID leadId, String status, OffsetDateTime topupDeadline,
                            OffsetDateTime closesAt, String inviteLink, List<Member> members) {
    }
}
