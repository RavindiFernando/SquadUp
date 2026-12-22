package dev.squadup.wallet.split;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import org.junit.jupiter.api.Test;

class SplitCalculatorTest {

    private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");

    @Test
    void equalSplitGivesTheLeftoverCentToOneMemberAndRotates() {
        // Rs 100 among 3 = 10000 cents: 3334 + 3333 + 3333.
        assertThat(SplitCalculator.equal(10_000, List.of(C, A, B), 0)).containsExactly(
                Map.entry(A, 3334L), Map.entry(B, 3333L), Map.entry(C, 3333L));
        assertThat(SplitCalculator.equal(10_000, List.of(A, B, C), 1)).containsEntry(B, 3334L);
        assertThat(SplitCalculator.equal(10_000, List.of(A, B, C), 2)).containsEntry(C, 3334L);
        assertThat(SplitCalculator.equal(10_000, List.of(A, B, C), 3)).containsEntry(A, 3334L);
    }

    @Test
    void customSplitMustAddUpToTheTotal() {
        assertThat(SplitCalculator.custom(1_000, Map.of(A, 700L, B, 300L))).containsEntry(A, 700L).containsEntry(B, 300L);
        assertThatThrownBy(() -> SplitCalculator.custom(1_000, Map.of(A, 700L, B, 200L)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("not the total");
        assertThatThrownBy(() -> SplitCalculator.custom(1_000, Map.of(A, 1_000L, B, 0L)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void byItemSplitChargesEachItemOnlyToItsMembers() {
        // Rice and curry for all three (Rs 30), beer for A and B only (Rs 20).
        var shares = SplitCalculator.byItem(5_000, List.of(
                new SplitCalculator.Item(3_000, List.of(A, B, C)),
                new SplitCalculator.Item(2_000, List.of(A, B))), 0);
        assertThat(shares).containsEntry(A, 2_000L).containsEntry(B, 2_000L).containsEntry(C, 1_000L);
    }

    @Test
    void rejectsDuplicateMembersAndNonPositiveAmounts() {
        assertThatThrownBy(() -> SplitCalculator.equal(100, List.of(A, A), 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SplitCalculator.equal(0, List.of(A), 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> SplitCalculator.equal(100, List.of(), 0)).isInstanceOf(IllegalArgumentException.class);
    }
}
