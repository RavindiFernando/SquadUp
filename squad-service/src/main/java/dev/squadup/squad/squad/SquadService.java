package dev.squadup.squad.squad;

import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.squadup.platform.outbox.OutboxWriter;
import dev.squadup.squad.SquadExceptions.Conflict;
import dev.squadup.squad.SquadExceptions.Forbidden;
import dev.squadup.squad.SquadExceptions.NotFound;
import dev.squadup.squad.squad.SquadModels.CreateSquad;
import dev.squadup.squad.squad.SquadModels.InvitePreview;
import dev.squadup.squad.squad.SquadModels.Member;
import dev.squadup.squad.squad.SquadModels.SquadSummary;
import dev.squadup.squad.squad.SquadModels.SquadType;
import dev.squadup.squad.squad.SquadModels.SquadView;

/**
 * Squads and membership. Every change is written with an outbox event in the same transaction, so
 * the Wallet (which consumes {@code squad.events}) always ends up with the same members.
 *
 * <p>Membership changes lock the squad row first, so the member limit holds under concurrent joins
 * and a close cannot interleave with a join.
 */
@Service
public class SquadService {

    private record SquadRow(UUID id, String name, SquadType type, UUID leadId, String status, OffsetDateTime topupDeadline,
                            OffsetDateTime closesAt, String inviteToken) {
    }

    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final OutboxWriter outbox;
    private final int maxMembers;
    private final String inviteBaseUrl;

    public SquadService(JdbcClient jdbc, OutboxWriter outbox,
                        @Value("${squadup.squad.max-members}") int maxMembers,
                        @Value("${squadup.squad.invite-base-url}") String inviteBaseUrl) {
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.maxMembers = maxMembers;
        this.inviteBaseUrl = inviteBaseUrl;
    }

    @Transactional
    public SquadView create(UUID leadId, CreateSquad request) {
        if (request.name() == null || request.name().isBlank()) {
            throw new IllegalArgumentException("A squad needs a name");
        }
        if (request.type() == null) {
            throw new IllegalArgumentException("A squad needs a type: TRIP, EVENT, HOUSE or GIFT");
        }
        if (request.topupDeadline() != null && request.closesAt() != null && request.topupDeadline().isAfter(request.closesAt())) {
            throw new IllegalArgumentException("The top-up deadline must come before the plan closes");
        }
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                        INSERT INTO squads (id, name, type, lead_id, topup_deadline, closes_at, invite_token)
                        VALUES (:id, :name, :type, :lead, :deadline, :closesAt, :token)""")
                .param("id", id)
                .param("name", request.name().trim())
                .param("type", request.type().name())
                .param("lead", leadId)
                .param("deadline", request.topupDeadline())
                .param("closesAt", request.closesAt())
                .param("token", newInviteToken())
                .update();
        insertMember(id, leadId, "LEAD");
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("leadId", leadId);
        event.put("name", request.name().trim());
        event.put("type", request.type().name());
        event.put("closesAt", request.closesAt() == null ? null : request.closesAt().toString());
        outbox.write(id, "SquadCreated", event);
        return view(id, leadId);
    }

    @Transactional(readOnly = true)
    public SquadView view(UUID squadId, UUID callerId) {
        SquadRow squad = find(squadId);
        List<Member> members = members(squadId);
        boolean isMember = members.stream().anyMatch(m -> m.userId().equals(callerId));
        if (!isMember) {
            throw new Forbidden("You are not a member of this squad");
        }
        String invite = squad.leadId().equals(callerId) && "OPEN".equals(squad.status()) ? inviteBaseUrl + squad.inviteToken() : null;
        return new SquadView(squad.id(), squad.name(), squad.type(), squad.leadId(), squad.status(), squad.topupDeadline(),
                squad.closesAt(), invite, members);
    }

    /** Every squad the user is in or has been in, newest first. */
    @Transactional(readOnly = true)
    public List<SquadSummary> mine(UUID userId) {
        return jdbc.sql("""
                        SELECT s.id, s.name, s.type, s.status, s.created_at, m.role, m.left_at IS NULL AS active,
                               (SELECT count(*) FROM squad_members x WHERE x.squad_id = s.id AND x.left_at IS NULL) AS member_count
                        FROM squad_members m JOIN squads s ON s.id = m.squad_id
                        WHERE m.user_id = :user
                        ORDER BY s.created_at DESC""")
                .param("user", userId)
                .query((rs, n) -> new SquadSummary(rs.getObject("id", UUID.class), rs.getString("name"),
                        SquadType.valueOf(rs.getString("type")), rs.getString("status"), rs.getString("role"), rs.getBoolean("active"),
                        rs.getInt("member_count"), rs.getObject("created_at", OffsetDateTime.class)))
                .list();
    }

    /** Lets someone with the link see which squad they are about to join. */
    @Transactional(readOnly = true)
    public InvitePreview preview(String inviteToken, UUID userId) {
        UUID squadId = jdbc.sql("SELECT id FROM squads WHERE invite_token = :token")
                .param("token", inviteToken).query(UUID.class).optional()
                .orElseThrow(() -> new NotFound("This invite link is not valid"));
        SquadRow squad = find(squadId);
        List<Member> members = members(squadId);
        String leadName = members.stream().filter(m -> m.userId().equals(squad.leadId())).map(Member::displayName)
                .findFirst().orElse(null);
        boolean alreadyMember = members.stream().anyMatch(m -> m.userId().equals(userId) && m.active());
        int active = (int) members.stream().filter(Member::active).count();
        return new InvitePreview(squad.name(), squad.type(), leadName, squad.status(), active, maxMembers, alreadyMember);
    }

    /** Joins through the invite link the lead shared (for example on WhatsApp). */
    @Transactional
    public SquadView join(String inviteToken, UUID userId) {
        UUID squadId = jdbc.sql("SELECT id FROM squads WHERE invite_token = :token")
                .param("token", inviteToken).query(UUID.class).optional()
                .orElseThrow(() -> new NotFound("This invite link is not valid"));
        SquadRow squad = lock(squadId);
        requireOpen(squad);
        String existing = jdbc.sql("""
                        SELECT CASE WHEN left_at IS NULL THEN 'ACTIVE' ELSE 'LEFT' END FROM squad_members
                        WHERE squad_id = :squad AND user_id = :user""")
                .param("squad", squadId).param("user", userId).query(String.class).optional().orElse(null);
        if ("ACTIVE".equals(existing)) {
            return view(squadId, userId);
        }
        if ("LEFT".equals(existing)) {
            throw new Conflict("You left this squad; your share was refunded, so you cannot rejoin it");
        }
        if (activeMemberCount(squadId) >= maxMembers) {
            throw new Conflict("This squad is full (" + maxMembers + " members)");
        }
        insertMember(squadId, userId, "MEMBER");
        outbox.write(squadId, "MemberJoined", Map.of("memberId", userId));
        return view(squadId, userId);
    }

    /** A member leaves: the Wallet refunds their unspent balance and future spends exclude them. */
    @Transactional
    public void leave(UUID squadId, UUID userId) {
        SquadRow squad = lock(squadId);
        requireOpen(squad);
        if (squad.leadId().equals(userId)) {
            throw new Conflict("The lead cannot leave; close the plan instead");
        }
        markLeft(squadId, userId);
        outbox.write(squadId, "MemberLeft", Map.of("memberId", userId));
    }

    /** The lead removes a member, for example someone who never topped up by the deadline. */
    @Transactional
    public void remove(UUID squadId, UUID leadId, UUID memberId) {
        SquadRow squad = lock(squadId);
        requireLead(squad, leadId);
        requireOpen(squad);
        if (squad.leadId().equals(memberId)) {
            throw new Conflict("The lead cannot remove themselves");
        }
        markLeft(squadId, memberId);
        outbox.write(squadId, "MemberRemoved", Map.of("memberId", memberId, "removedBy", leadId));
    }

    /** The lead closes the plan. The Wallet refunds every leftover, then reports WalletClosed. */
    @Transactional
    public void close(UUID squadId, UUID leadId) {
        SquadRow squad = lock(squadId);
        requireLead(squad, leadId);
        startClosing(squad, "lead");
    }

    // ------------------------------------------------------------ driven by the Wallet's events and by jobs

    @Transactional
    public void recordTopup(UUID squadId, UUID memberId, long amountCents) {
        jdbc.sql("UPDATE squad_members SET topped_up_cents = topped_up_cents + :amount WHERE squad_id = :squad AND user_id = :user")
                .param("amount", amountCents).param("squad", squadId).param("user", memberId).update();
    }

    @Transactional
    public void markClosed(UUID squadId) {
        jdbc.sql("UPDATE squads SET status = 'CLOSED' WHERE id = :id").param("id", squadId).update();
    }

    /** Closes every open plan whose end date has passed. Returns how many started closing. */
    @Transactional
    public int closeDuePlans() {
        List<UUID> due = jdbc.sql("""
                        SELECT id FROM squads WHERE status = 'OPEN' AND closes_at <= now()
                        ORDER BY closes_at LIMIT 100 FOR UPDATE SKIP LOCKED""")
                .query(UUID.class).list();
        due.forEach(id -> startClosing(find(id), "end-date"));
        return due.size();
    }

    /**
     * Sends a reminder to members who have not topped up when the deadline is near, and tells the lead
     * who is still unfunded once it has passed. Each notice goes out once per squad.
     */
    @Transactional
    public int sendDeadlineNotices(java.time.Duration remindBefore) {
        int sent = 0;
        List<UUID> remind = jdbc.sql("""
                        SELECT id FROM squads WHERE status = 'OPEN' AND reminder_sent_at IS NULL
                          AND topup_deadline > now() AND topup_deadline <= now() + :before * interval '1 second'
                        FOR UPDATE SKIP LOCKED""")
                .param("before", remindBefore.toSeconds()).query(UUID.class).list();
        for (UUID id : remind) {
            outbox.write(id, "TopUpReminder", Map.of("unfundedMembers", unfunded(id)));
            jdbc.sql("UPDATE squads SET reminder_sent_at = now() WHERE id = :id").param("id", id).update();
            sent++;
        }
        List<UUID> passed = jdbc.sql("""
                        SELECT id FROM squads WHERE status = 'OPEN' AND deadline_notice_sent_at IS NULL AND topup_deadline <= now()
                        FOR UPDATE SKIP LOCKED""")
                .query(UUID.class).list();
        for (UUID id : passed) {
            outbox.write(id, "TopUpDeadlinePassed", Map.of("leadId", find(id).leadId(), "unfundedMembers", unfunded(id)));
            jdbc.sql("UPDATE squads SET deadline_notice_sent_at = now() WHERE id = :id").param("id", id).update();
            sent++;
        }
        return sent;
    }

    // ------------------------------------------------------------ internals

    private void startClosing(SquadRow squad, String reason) {
        if (!"OPEN".equals(squad.status())) {
            return;
        }
        jdbc.sql("UPDATE squads SET status = 'CLOSING' WHERE id = :id").param("id", squad.id()).update();
        outbox.write(squad.id(), "SquadClosing", Map.of("reason", reason));
    }

    private void markLeft(UUID squadId, UUID userId) {
        int updated = jdbc.sql("UPDATE squad_members SET left_at = now() WHERE squad_id = :squad AND user_id = :user AND left_at IS NULL")
                .param("squad", squadId).param("user", userId).update();
        if (updated == 0) {
            throw new NotFound("That person is not an active member of this squad");
        }
    }

    private List<String> unfunded(UUID squadId) {
        return jdbc.sql("""
                        SELECT user_id FROM squad_members
                        WHERE squad_id = :squad AND left_at IS NULL AND topped_up_cents = 0 ORDER BY joined_at""")
                .param("squad", squadId).query(UUID.class).list().stream().map(UUID::toString).toList();
    }

    private void insertMember(UUID squadId, UUID userId, String role) {
        jdbc.sql("INSERT INTO squad_members (squad_id, user_id, role) VALUES (:squad, :user, :role)")
                .param("squad", squadId).param("user", userId).param("role", role).update();
    }

    private long activeMemberCount(UUID squadId) {
        return jdbc.sql("SELECT count(*) FROM squad_members WHERE squad_id = :squad AND left_at IS NULL")
                .param("squad", squadId).query(Long.class).single();
    }

    private List<Member> members(UUID squadId) {
        return jdbc.sql("""
                        SELECT m.user_id, u.display_name, m.role, m.left_at IS NULL AS active, m.topped_up_cents
                        FROM squad_members m JOIN users u ON u.id = m.user_id
                        WHERE m.squad_id = :squad ORDER BY m.joined_at""")
                .param("squad", squadId)
                .query((rs, n) -> new Member(rs.getObject("user_id", UUID.class), rs.getString("display_name"), rs.getString("role"),
                        rs.getBoolean("active"), rs.getLong("topped_up_cents"), rs.getLong("topped_up_cents") > 0))
                .list();
    }

    private SquadRow find(UUID squadId) {
        return query("SELECT * FROM squads WHERE id = :id", squadId);
    }

    private SquadRow lock(UUID squadId) {
        return query("SELECT * FROM squads WHERE id = :id FOR UPDATE", squadId);
    }

    private SquadRow query(String sql, UUID squadId) {
        return jdbc.sql(sql).param("id", squadId)
                .query((rs, n) -> new SquadRow(rs.getObject("id", UUID.class), rs.getString("name"),
                        SquadType.valueOf(rs.getString("type")), rs.getObject("lead_id", UUID.class), rs.getString("status"),
                        rs.getObject("topup_deadline", OffsetDateTime.class), rs.getObject("closes_at", OffsetDateTime.class),
                        rs.getString("invite_token")))
                .optional()
                .orElseThrow(() -> new NotFound("No squad " + squadId));
    }

    private static void requireOpen(SquadRow squad) {
        if (!"OPEN".equals(squad.status())) {
            throw new Conflict("This plan is closing or closed");
        }
    }

    private static void requireLead(SquadRow squad, UUID userId) {
        if (!squad.leadId().equals(userId)) {
            throw new Forbidden("Only the squad lead can do this");
        }
    }

    private static String newInviteToken() {
        byte[] bytes = new byte[18];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
