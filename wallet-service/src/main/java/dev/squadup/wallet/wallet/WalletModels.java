package dev.squadup.wallet.wallet;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import dev.squadup.wallet.split.SplitCalculator;
import dev.squadup.wallet.split.SplitMethod;

/** Commands and results of the wallet operations. */
public final class WalletModels {

    private WalletModels() {
    }

    public enum TopupMethod { CARD, LANKAQR, BANK_TRANSFER }

    public enum RefundState { REQUESTED, SENT, CONFIRMED, FAILED }

    /**
     * Pay a merchant from the pool. {@code members} is used by EQUAL, {@code amounts} by CUSTOM and
     * {@code items} by BY_ITEM.
     */
    public record SpendCommand(UUID merchantId, long totalCents, SplitMethod method, List<UUID> members,
                               Map<UUID, Long> amounts, List<SplitCalculator.Item> items, String description) {
    }

    public record SpendResult(long transactionId, Map<UUID, Long> shares, boolean replayed) {
    }

    public record TopupResult(long transactionId, boolean replayed, boolean refundedBecauseClosed) {
    }

    public record MemberBalance(UUID memberId, long availableCents, long reservedCents, boolean active) {
    }

    public record WalletView(UUID squadId, String status, long poolCents, List<MemberBalance> members) {
    }

    public record RefundView(long id, long topupId, UUID memberId, long amountCents, RefundState state) {
    }

    public enum ActivityKind { TOPUP, SPEND, REFUND }

    /**
     * One line of a squad's statement, newest first. {@code memberId} is who topped up, who paid or who
     * is being refunded. {@code detail} is the top-up method or the spend's description; {@code state} is
     * set for refunds; {@code shares} (what each tagged member paid) for spends.
     */
    public record ActivityItem(ActivityKind kind, long id, OffsetDateTime at, UUID memberId, long amountCents, String detail,
                               RefundState state, Map<UUID, Long> shares) {
    }

    /**
     * One squad's money, counted from the business tables and checked against the ledger balances:
     * everything topped up is either still in the pool, paid to merchants, or refunded (or on its way).
     */
    public record Reconciliation(UUID squadId, long topupCount, long toppedUpCents, long spendCount, long spentCents,
                                 long capturedCents, long refundedCents, long poolCents, long negativeBalances) {

        public boolean balanced() {
            return negativeBalances == 0 && toppedUpCents == poolCents + spentCents + capturedCents + refundedCents;
        }
    }
}
