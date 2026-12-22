package dev.squadup.wallet.refund;

import java.util.ArrayList;
import java.util.List;

/**
 * Splits a member's refund across their own top-ups: newest top-up first, never more than what is
 * left unrefunded on each. Example: Rs 10,000 by card, then Rs 5,000 by LankaQR, with Rs 7,000 to
 * refund, gives Rs 5,000 to LankaQR and Rs 2,000 to the card.
 */
public final class RefundAllocator {

    public record RefundableTopup(long topupId, long remainingCents) {
    }

    public record Allocation(long topupId, long amountCents) {
    }

    private RefundAllocator() {
    }

    /** @param newestFirst the member's top-ups, newest first */
    public static List<Allocation> allocate(long refundCents, List<RefundableTopup> newestFirst) {
        if (refundCents <= 0) {
            throw new IllegalArgumentException("Refund must be positive, got " + refundCents);
        }
        List<Allocation> allocations = new ArrayList<>();
        long left = refundCents;
        for (RefundableTopup topup : newestFirst) {
            if (left == 0) {
                break;
            }
            long take = Math.min(left, topup.remainingCents());
            if (take > 0) {
                allocations.add(new Allocation(topup.topupId(), take));
                left -= take;
            }
        }
        if (left > 0) {
            // A member's balance can never exceed what they topped up and have not had back.
            throw new IllegalStateException("Refund of " + refundCents + " cents exceeds refundable top-ups by " + left);
        }
        return allocations;
    }
}
