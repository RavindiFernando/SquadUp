package dev.squadup.wallet.split;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.LongRange;

class SplitCalculatorPropertiesTest {

    @Property
    void equalSharesAlwaysSumToTheTotalAndDifferByAtMostOneCent(
            @ForAll @LongRange(min = 1, max = 100_000_000) long total,
            @ForAll @IntRange(min = 1, max = 20) int memberCount,
            @ForAll long rotation) {
        Map<UUID, Long> shares = SplitCalculator.equal(total, members(memberCount), rotation);

        assertThat(shares).hasSize(memberCount);
        assertThat(shares.values().stream().mapToLong(Long::longValue).sum()).isEqualTo(total);
        long min = shares.values().stream().mapToLong(Long::longValue).min().orElseThrow();
        long max = shares.values().stream().mapToLong(Long::longValue).max().orElseThrow();
        assertThat(max - min).isLessThanOrEqualTo(1);
    }

    @Property
    void overAFullRotationEveryMemberPaysTheSame(
            @ForAll @LongRange(min = 1, max = 1_000_000) long total,
            @ForAll @IntRange(min = 1, max = 20) int memberCount) {
        List<UUID> members = members(memberCount);
        Map<UUID, Long> paid = new java.util.HashMap<>();
        for (int rotation = 0; rotation < memberCount; rotation++) {
            SplitCalculator.equal(total, members, rotation).forEach((m, c) -> paid.merge(m, c, Long::sum));
        }
        assertThat(paid.values()).containsOnly(total);
    }

    private static List<UUID> members(int count) {
        List<UUID> members = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            members.add(UUID.randomUUID());
        }
        return members;
    }
}
