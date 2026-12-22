package dev.squadup.wallet.wallet;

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
}
