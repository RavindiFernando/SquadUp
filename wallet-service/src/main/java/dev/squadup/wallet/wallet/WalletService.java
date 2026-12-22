package dev.squadup.wallet.wallet;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import dev.squadup.wallet.ledger.AccountType;
import dev.squadup.wallet.ledger.Entry;
import dev.squadup.wallet.ledger.Ledger;
import dev.squadup.wallet.ledger.LedgerRepository;
import dev.squadup.wallet.ledger.LedgerRepository.AccountRef;
import dev.squadup.wallet.ledger.LedgerRepository.MemberEntry;
import dev.squadup.wallet.ledger.LedgerRepository.StoredTransaction;
import dev.squadup.wallet.ledger.TransactionType;
import dev.squadup.platform.outbox.OutboxWriter;
import dev.squadup.wallet.refund.RefundAllocator;
import dev.squadup.wallet.refund.RefundAllocator.Allocation;
import dev.squadup.wallet.split.SplitCalculator;
import dev.squadup.wallet.wallet.WalletExceptions.Conflict;
import dev.squadup.wallet.wallet.WalletExceptions.NotFound;
import dev.squadup.wallet.wallet.WalletModels.MemberBalance;
import dev.squadup.wallet.wallet.WalletModels.RefundState;
import dev.squadup.wallet.wallet.WalletModels.RefundView;
import dev.squadup.wallet.wallet.WalletModels.SpendCommand;
import dev.squadup.wallet.wallet.WalletModels.SpendResult;
import dev.squadup.wallet.wallet.WalletModels.TopupMethod;
import dev.squadup.wallet.wallet.WalletModels.TopupResult;
import dev.squadup.wallet.wallet.WalletModels.WalletView;
import dev.squadup.wallet.wallet.WalletRepository.ReservationRow;

/**
 * Every money movement in SquadUp. Each public method is one database transaction.
 *
 * <p>Lock order, everywhere: the squad wallet row first (shared for normal work, exclusive for
 * close), then reservation rows, then balance rows in account-ID order, then top-up rows.
 */
@Service
public class WalletService {

    static final String GATEWAY = "gateway";
    static final String SYSTEM = "system";
    private static final Logger log = LoggerFactory.getLogger(WalletService.class);

    static final String TICKETING = "ticketing";
    private static final String NO_HASH = "-";

    private final Ledger ledger;
    private final LedgerRepository accounts;
    private final WalletRepository wallets;
    private final OutboxWriter outbox;
    private final WalletMetrics metrics;

    public WalletService(Ledger ledger, LedgerRepository accounts, WalletRepository wallets, OutboxWriter outbox,
                         WalletMetrics metrics) {
        this.ledger = ledger;
        this.accounts = accounts;
        this.wallets = wallets;
        this.outbox = outbox;
        this.metrics = metrics;
    }

    // ---------------------------------------------------------------- wallets and members

    @Transactional
    public void openWallet(UUID squadId, Collection<UUID> memberIds, UUID leadId) {
        wallets.insertWalletIfAbsent(squadId, leadId);
        requireOpen(squadId, wallets.lockWalletShared(squadId).orElseThrow());
        memberIds.forEach(m -> openMemberAccounts(squadId, m));
    }

    @Transactional
    public void addMember(UUID squadId, UUID memberId) {
        requireOpen(squadId, lockShared(squadId));
        openMemberAccounts(squadId, memberId);
    }

    @Transactional(readOnly = true)
    public WalletView view(UUID squadId) {
        String status = wallets.walletStatus(squadId).orElseThrow(() -> new NotFound("No wallet for squad " + squadId));
        Map<UUID, MemberBalance> members = new TreeMap<>();
        for (AccountRef member : allMemberAccounts(squadId)) {
            long available = accounts.balance(member.id());
            long reserved = accounts.balance(holdAccount(squadId, member.ownerId()).id());
            members.put(member.ownerId(), new MemberBalance(member.ownerId(), available, reserved, !member.closed()));
        }
        long pool = members.values().stream().mapToLong(m -> m.availableCents() + m.reservedCents()).sum();
        return new WalletView(squadId, status, pool, List.copyOf(members.values()));
    }

    @Transactional(readOnly = true)
    public List<RefundView> refunds(UUID squadId) {
        return wallets.refunds(squadId);
    }

    /** The squad's statement, newest first (the last 100 lines). */
    @Transactional(readOnly = true)
    public List<WalletModels.ActivityItem> activity(UUID squadId) {
        wallets.walletStatus(squadId).orElseThrow(() -> new NotFound("No wallet for squad " + squadId));
        return wallets.activity(squadId, 100);
    }

    @Transactional(readOnly = true)
    public WalletModels.Reconciliation reconcile(UUID squadId) {
        long pool = view(squadId).poolCents();
        return wallets.reconcile(squadId, pool);
    }

    /** Whether the user has (or had) an account in the squad: members who left can still see their statement. */
    @Transactional(readOnly = true)
    public boolean isMember(UUID squadId, UUID userId) {
        return accounts.findAccount(memberCode(squadId, userId)).isPresent();
    }

    // ---------------------------------------------------------------- top-ups

    /**
     * Credits a confirmed gateway payment to the member, exactly once per gateway payment ID. A top-up
     * that lands after the member left or the plan closed is refunded straight away.
     */
    @Transactional
    public TopupResult confirmTopup(String gatewayPaymentId, UUID squadId, UUID memberId, TopupMethod method,
                                    long amountCents) {
        String status = lockShared(squadId);
        AccountRef member = memberAccount(squadId, memberId);

        var txId = accounts.insertTransaction(TransactionType.TOPUP, squadId, GATEWAY, "topup:" + gatewayPaymentId, NO_HASH);
        if (txId.isEmpty()) {
            metrics.replayed("topup");
            return new TopupResult(accounts.findTransaction(GATEWAY, "topup:" + gatewayPaymentId).id(), true, false);
        }
        ledger.post(txId.get(), List.of(
                Entry.debit(systemAccount("gateway_clearing"), amountCents),
                Entry.credit(member.id(), amountCents)));
        wallets.insertTopup(squadId, memberId, method, amountCents, gatewayPaymentId, txId.get());
        wallets.markIntentSucceeded(gatewayPaymentId);
        outbox.write(squadId, "TopupCredited", Map.of("transactionId", txId.get(), "memberId", memberId,
                "amountCents", amountCents, "method", method.name()));
        metrics.moneyMoved("topup", amountCents);

        boolean lateTopup = !"OPEN".equals(status) || member.closed();
        if (lateTopup) {
            refundBalance(squadId, memberId, "refund:late-topup:" + gatewayPaymentId);
        }
        return new TopupResult(txId.get(), false, lateTopup);
    }

    // ---------------------------------------------------------------- spends

    /**
     * Pays a merchant from the pool, charging only the tagged members. Goes through only if every
     * tagged member can cover their share; otherwise nothing is written and every shortfall is reported.
     * A repeat of the same idempotency key returns the first result.
     */
    @Transactional
    public SpendResult spend(UUID squadId, String callerId, String idempotencyKey, SpendCommand command) {
        requireOpen(squadId, lockShared(squadId));
        requireActiveMember(squadId, UUID.fromString(callerId));
        String hash = hash(squadId, command);

        var txId = accounts.insertTransaction(TransactionType.SPEND, squadId, callerId, idempotencyKey, hash);
        if (txId.isEmpty()) {
            StoredTransaction first = accounts.findTransaction(callerId, idempotencyKey);
            if (!first.requestHash().equals(hash) || first.type() != TransactionType.SPEND) {
                throw new Conflict("Idempotency key " + idempotencyKey + " was already used for a different request");
            }
            metrics.replayed("spend");
            return new SpendResult(first.id(), sharesOf(first.id()), true);
        }

        Map<UUID, Long> shares = switch (command.method()) {
            case EQUAL -> SplitCalculator.equal(command.totalCents(), command.members(), txId.get());
            case CUSTOM -> SplitCalculator.custom(command.totalCents(), command.amounts());
            case BY_ITEM -> SplitCalculator.byItem(command.totalCents(), command.items(), txId.get());
        };

        List<Entry> entries = new ArrayList<>();
        for (Map.Entry<UUID, Long> share : shares.entrySet()) {
            entries.add(Entry.debit(requireActiveMember(squadId, share.getKey()).id(), share.getValue()));
        }
        entries.add(Entry.credit(merchantAccount(command.merchantId()), command.totalCents()));
        ledger.post(txId.get(), entries);

        String tagged = shares.keySet().stream().map(id -> "\"" + id + "\"").collect(Collectors.joining(",", "[", "]"));
        wallets.insertSpend(squadId, command.merchantId(), command.totalCents(), command.method().name(), tagged,
                command.description(), txId.get());
        outbox.write(squadId, "SpendPosted", Map.of("transactionId", txId.get(), "merchantId", command.merchantId(),
                "totalCents", command.totalCents(), "shares", stringKeys(shares)));
        metrics.moneyMoved("spend", command.totalCents());
        return new SpendResult(txId.get(), shares, false);
    }

    // ---------------------------------------------------------------- ticket reservations

    /**
     * Reserves each member's ticket money when the squad joins the queue. If any member is short, the
     * squad cannot join until they top up or the lead removes them.
     */
    @Transactional
    public long reserve(UUID squadId, String sagaId, List<UUID> memberIds, long amountEachCents, Instant expiresAt) {
        requireOpen(squadId, lockShared(squadId));
        var txId = accounts.insertTransaction(TransactionType.RESERVE, squadId, TICKETING, "reserve:" + sagaId, NO_HASH);
        if (txId.isEmpty()) {
            return accounts.findTransaction(TICKETING, "reserve:" + sagaId).id();
        }
        List<Entry> entries = new ArrayList<>();
        for (UUID memberId : memberIds.stream().sorted().toList()) {
            entries.add(Entry.debit(requireActiveMember(squadId, memberId).id(), amountEachCents));
            entries.add(Entry.credit(holdAccount(squadId, memberId).id(), amountEachCents));
        }
        ledger.post(txId.get(), entries);
        memberIds.forEach(m -> wallets.insertReservation(squadId, m, sagaId, amountEachCents, expiresAt));
        outbox.write(squadId, "TicketMoneyReserved", Map.of("transactionId", txId.get(), "sagaId", sagaId,
                "members", memberIds.stream().map(UUID::toString).toList(), "amountEachCents", amountEachCents));
        return txId.get();
    }

    /** Turns reservations into a payment to the event organiser. Cannot fail for lack of money. */
    @Transactional
    public long capture(String sagaId, UUID merchantId, List<UUID> memberIds) {
        List<ReservationRow> reservations = wallets.lockActiveReservations(sagaId, memberIds);
        var existing = findExisting(TICKETING, "capture:" + sagaId);
        if (existing != null) {
            return existing;
        }
        if (reservations.size() != memberIds.size()) {
            throw new IllegalStateException("Saga " + sagaId + " has " + reservations.size()
                    + " active reservations for " + memberIds.size() + " members");
        }
        UUID squadId = reservations.getFirst().squadId();
        lockShared(squadId);
        long txId = accounts.insertTransaction(TransactionType.CAPTURE, squadId, TICKETING, "capture:" + sagaId, NO_HASH)
                .orElseThrow();
        List<Entry> entries = new ArrayList<>();
        long total = 0;
        for (ReservationRow r : reservations) {
            entries.add(Entry.debit(holdAccount(squadId, r.memberId()).id(), r.amountCents()));
            total += r.amountCents();
        }
        entries.add(Entry.credit(merchantAccount(merchantId), total));
        ledger.post(txId, entries);
        wallets.setReservationStatus(reservations.stream().map(ReservationRow::id).toList(), "CAPTURED");
        outbox.write(squadId, "TicketMoneyCaptured", Map.of("transactionId", txId, "sagaId", sagaId, "totalCents", total));
        return txId;
    }

    /** Releases reservations back to members' balances; {@code memberIds == null} releases all of the saga's. */
    @Transactional
    public void release(String sagaId, List<UUID> memberIds) {
        releaseRows(wallets.lockActiveReservations(sagaId, memberIds), "saga:" + sagaId);
    }

    // ---------------------------------------------------------------- leaving and closing

    /** A member leaves (or the lead removes them): reservations released, unspent balance refunded. */
    @Transactional
    public void leave(UUID squadId, UUID memberId) {
        String status = lockShared(squadId);
        if (!"OPEN".equals(status) || memberAccount(squadId, memberId).closed()) {
            return;
        }
        releaseRows(wallets.lockActiveReservationsOfMember(squadId, memberId), "leave:" + memberId);
        refundBalance(squadId, memberId, "refund:leave:" + squadId + ":" + memberId);
        accounts.closeAccounts(squadId, memberId);
        outbox.write(squadId, "MemberLeft", Map.of("memberId", memberId));
    }

    /**
     * Closes the plan: waits for in-flight spends (exclusive lock), releases reservations, refunds every
     * member's leftover to their own top-ups and marks the wallet closed.
     */
    @Transactional
    public void close(UUID squadId) {
        String status = wallets.lockWalletExclusive(squadId).orElseThrow(() -> new NotFound("No wallet for squad " + squadId));
        if (!"OPEN".equals(status)) {
            return;
        }
        releaseRows(wallets.lockActiveReservationsOfSquad(squadId), "close");
        // Every member account, including members who left: a failed refund puts money back on a closed account.
        for (AccountRef member : accounts.allMemberAccounts(squadId)) {
            refundBalance(squadId, member.ownerId(), "refund:close:" + squadId + ":" + member.ownerId());
            accounts.closeAccounts(squadId, member.ownerId());
        }
        wallets.markClosed(squadId);
        outbox.write(squadId, "WalletClosed", Map.of("squadId", squadId));
    }

    // ---------------------------------------------------------------- refund lifecycle (gateway callbacks)

    @Transactional
    public void markRefundSent(long refundId, String gatewayRef) {
        RefundView refund = lockRefund(refundId);
        if (refund.state() == RefundState.REQUESTED) {
            wallets.setRefundState(refundId, RefundState.SENT, gatewayRef);
        }
    }

    /** The gateway paid the refund out: the money leaves gateway clearing. Repeats are ignored. */
    @Transactional
    public void confirmRefund(long refundId) {
        RefundView refund = lockRefund(refundId);
        if (refund.state() == RefundState.CONFIRMED) {
            return;
        }
        if (refund.state() == RefundState.FAILED) {
            throw new Conflict("Refund " + refundId + " already failed");
        }
        UUID squadId = wallets.refundSquad(refundId);
        long txId = accounts.insertTransaction(TransactionType.REFUND_CONFIRM, squadId, GATEWAY,
                "refund-confirm:" + refundId, NO_HASH).orElseThrow();
        ledger.post(txId, List.of(
                Entry.debit(systemAccount("refunds_pending"), refund.amountCents()),
                Entry.credit(systemAccount("gateway_clearing"), refund.amountCents())));
        wallets.setRefundState(refundId, RefundState.CONFIRMED, null);
        outbox.write(squadId, "RefundConfirmed", Map.of("refundId", refundId, "memberId", refund.memberId(),
                "amountCents", refund.amountCents()));
        metrics.moneyMoved("refund", refund.amountCents());
    }

    /** The gateway refused the refund: the money goes back to the member's balance for an admin to resolve. */
    @Transactional
    public void failRefund(long refundId) {
        RefundView refund = lockRefund(refundId);
        if (refund.state() == RefundState.FAILED) {
            return;
        }
        if (refund.state() == RefundState.CONFIRMED) {
            throw new Conflict("Refund " + refundId + " was already confirmed");
        }
        UUID squadId = wallets.refundSquad(refundId);
        long txId = accounts.insertTransaction(TransactionType.REFUND_REVERSAL, squadId, GATEWAY,
                "refund-fail:" + refundId, NO_HASH).orElseThrow();
        ledger.post(txId, List.of(
                Entry.debit(systemAccount("refunds_pending"), refund.amountCents()),
                Entry.credit(memberAccount(squadId, refund.memberId()).id(), refund.amountCents())));
        wallets.addRefunded(refund.topupId(), -refund.amountCents());
        wallets.setRefundState(refundId, RefundState.FAILED, null);
        outbox.write(squadId, "RefundFailed", Map.of("refundId", refundId, "memberId", refund.memberId(),
                "amountCents", refund.amountCents()));
        log.warn("Refund {} of {} cents to member {} failed at the gateway; the money is back in their balance "
                + "for an admin to resolve", refundId, refund.amountCents(), refund.memberId());
    }

    // ---------------------------------------------------------------- internals

    /** Moves the member's whole balance to refunds_pending, split across their top-ups newest first. */
    private void refundBalance(UUID squadId, UUID memberId, String idempotencyKey) {
        AccountRef member = memberAccount(squadId, memberId);
        long balance = accounts.lockBalances(List.of(member.id())).getFirst().balanceCents();
        if (balance == 0) {
            return;
        }
        var txId = accounts.insertTransaction(TransactionType.REFUND, squadId, SYSTEM, idempotencyKey, NO_HASH);
        if (txId.isEmpty()) {
            return;
        }
        List<Allocation> allocations = RefundAllocator.allocate(balance, wallets.lockRefundableTopups(squadId, memberId));
        ledger.post(txId.get(), List.of(
                Entry.debit(member.id(), balance),
                Entry.credit(systemAccount("refunds_pending"), balance)));
        for (Allocation allocation : allocations) {
            wallets.addRefunded(allocation.topupId(), allocation.amountCents());
            long refundId = wallets.insertRefund(allocation.topupId(), squadId, memberId, allocation.amountCents());
            outbox.write(squadId, "RefundRequested", Map.of("refundId", refundId, "topupId", allocation.topupId(),
                    "memberId", memberId, "amountCents", allocation.amountCents()));
        }
    }

    private void releaseRows(List<ReservationRow> reservations, String reason) {
        if (reservations.isEmpty()) {
            return;
        }
        UUID squadId = reservations.getFirst().squadId();
        String ids = reservations.stream().map(r -> Long.toString(r.id())).collect(Collectors.joining(","));
        var txId = accounts.insertTransaction(TransactionType.RELEASE, squadId, TICKETING, "release:" + ids, NO_HASH);
        if (txId.isEmpty()) {
            return;
        }
        List<Entry> entries = new ArrayList<>();
        for (ReservationRow r : reservations) {
            entries.add(Entry.debit(holdAccount(squadId, r.memberId()).id(), r.amountCents()));
            entries.add(Entry.credit(memberAccount(squadId, r.memberId()).id(), r.amountCents()));
        }
        ledger.post(txId.get(), entries);
        wallets.setReservationStatus(reservations.stream().map(ReservationRow::id).toList(), "RELEASED");
        outbox.write(squadId, "TicketMoneyReleased", Map.of("transactionId", txId.get(), "reason", reason));
    }

    private void openMemberAccounts(UUID squadId, UUID memberId) {
        accounts.openAccount(memberCode(squadId, memberId), AccountType.MEMBER, squadId, memberId);
        accounts.openAccount("member_hold:" + squadId + ":" + memberId, AccountType.MEMBER_HOLD, squadId, memberId);
    }

    private String lockShared(UUID squadId) {
        return wallets.lockWalletShared(squadId).orElseThrow(() -> new NotFound("No wallet for squad " + squadId));
    }

    private void requireOpen(UUID squadId, String status) {
        if (!"OPEN".equals(status)) {
            throw new Conflict("The wallet for squad " + squadId + " is closed");
        }
    }

    private AccountRef memberAccount(UUID squadId, UUID memberId) {
        return accounts.findAccount(memberCode(squadId, memberId))
                .orElseThrow(() -> new NotFound("Member " + memberId + " is not in squad " + squadId));
    }

    private AccountRef requireActiveMember(UUID squadId, UUID memberId) {
        AccountRef account = memberAccount(squadId, memberId);
        if (account.closed()) {
            throw new Conflict("Member " + memberId + " has left squad " + squadId);
        }
        return account;
    }

    private AccountRef holdAccount(UUID squadId, UUID memberId) {
        return accounts.findAccount("member_hold:" + squadId + ":" + memberId).orElseThrow();
    }

    private List<AccountRef> allMemberAccounts(UUID squadId) {
        return accounts.allMemberAccounts(squadId);
    }

    private long merchantAccount(UUID merchantId) {
        if (merchantId == null) {
            throw new IllegalArgumentException("merchantId is required");
        }
        return accounts.openAccount("merchant:" + merchantId, AccountType.MERCHANT, null, merchantId);
    }

    private long systemAccount(String code) {
        return accounts.findAccount(code).orElseThrow().id();
    }

    private RefundView lockRefund(long refundId) {
        return wallets.lockRefund(refundId).orElseThrow(() -> new NotFound("No refund " + refundId));
    }

    private Long findExisting(String callerId, String key) {
        try {
            return accounts.findTransaction(callerId, key).id();
        } catch (org.springframework.dao.EmptyResultDataAccessException notFound) {
            return null;
        }
    }

    private Map<UUID, Long> sharesOf(long transactionId) {
        Map<UUID, Long> shares = new LinkedHashMap<>();
        for (MemberEntry entry : accounts.memberEntries(transactionId)) {
            shares.merge(entry.memberId(), entry.amountCents(), Long::sum);
        }
        return shares;
    }

    private static String memberCode(UUID squadId, UUID memberId) {
        return "member:" + squadId + ":" + memberId;
    }

    private static Map<String, Long> stringKeys(Map<UUID, Long> shares) {
        Map<String, Long> out = new LinkedHashMap<>();
        shares.forEach((k, v) -> out.put(k.toString(), v));
        return out;
    }

    /** Fingerprint of a spend request, so a reused idempotency key with a different body is refused. */
    private static String hash(UUID squadId, SpendCommand c) {
        String canonical = String.join("|", squadId.toString(), String.valueOf(c.merchantId()), Long.toString(c.totalCents()),
                String.valueOf(c.method()), String.valueOf(c.members() == null ? null : c.members().stream().sorted().toList()),
                String.valueOf(c.amounts() == null ? null : new TreeMap<>(c.amounts())), String.valueOf(c.items()),
                String.valueOf(c.description()));
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(canonical.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
