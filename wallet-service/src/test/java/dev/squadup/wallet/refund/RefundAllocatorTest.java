package dev.squadup.wallet.refund;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.squadup.wallet.refund.RefundAllocator.Allocation;
import dev.squadup.wallet.refund.RefundAllocator.RefundableTopup;

class RefundAllocatorTest {

    @Test
    void refundsNewestTopupFirstAndNeverMoreThanEachTopup() {
        // Design doc example: Rs 10,000 by card, then Rs 5,000 by LankaQR, Rs 7,000 left.
        var card = new RefundableTopup(1, 1_000_000);
        var lankaQr = new RefundableTopup(2, 500_000);

        assertThat(RefundAllocator.allocate(700_000, List.of(lankaQr, card)))
                .containsExactly(new Allocation(2, 500_000), new Allocation(1, 200_000));
    }

    @Test
    void skipsFullyRefundedTopups() {
        assertThat(RefundAllocator.allocate(100, List.of(new RefundableTopup(3, 0), new RefundableTopup(1, 500))))
                .containsExactly(new Allocation(1, 100));
    }

    @Test
    void refusesToRefundMoreThanWasToppedUp() {
        assertThatThrownBy(() -> RefundAllocator.allocate(600, List.of(new RefundableTopup(1, 500))))
                .isInstanceOf(IllegalStateException.class);
    }
}
