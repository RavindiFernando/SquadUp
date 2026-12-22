package dev.squadup.wallet.split;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Works out each tagged member's share of a payment, in whole cents. Shares always sum to the total.
 *
 * <p>When an amount does not divide evenly, the leftover cents go one each to members in ID order,
 * starting at a position set by {@code rotation} (the ledger transaction ID), so the same person
 * does not always pay the extra cent.
 */
public final class SplitCalculator {

    public record Item(long amountCents, List<UUID> members) {
    }

    private SplitCalculator() {
    }

    public static Map<UUID, Long> equal(long totalCents, List<UUID> members, long rotation) {
        requirePositive(totalCents);
        List<UUID> ordered = distinctSorted(members);
        int n = ordered.size();
        long base = totalCents / n;
        long leftover = totalCents % n;
        int start = Math.floorMod(rotation, n);

        Map<UUID, Long> shares = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int distanceFromStart = Math.floorMod(i - start, n);
            shares.put(ordered.get(i), base + (distanceFromStart < leftover ? 1 : 0));
        }
        return shares;
    }

    public static Map<UUID, Long> custom(long totalCents, Map<UUID, Long> amounts) {
        requirePositive(totalCents);
        if (amounts == null || amounts.isEmpty()) {
            throw new IllegalArgumentException("A custom split needs at least one member amount");
        }
        long sum = 0;
        for (Map.Entry<UUID, Long> amount : amounts.entrySet()) {
            if (amount.getValue() == null || amount.getValue() <= 0) {
                throw new IllegalArgumentException("Each custom amount must be positive (member " + amount.getKey() + ")");
            }
            sum += amount.getValue();
        }
        if (sum != totalCents) {
            throw new IllegalArgumentException("Custom amounts sum to " + sum + " cents, not the total " + totalCents);
        }
        return new LinkedHashMap<>(new TreeMap<>(amounts));
    }

    public static Map<UUID, Long> byItem(long totalCents, List<Item> items, long rotation) {
        requirePositive(totalCents);
        if (items == null || items.isEmpty()) {
            throw new IllegalArgumentException("A by-item split needs at least one item");
        }
        Map<UUID, Long> shares = new TreeMap<>();
        long sum = 0;
        for (int i = 0; i < items.size(); i++) {
            Item item = items.get(i);
            equal(item.amountCents(), item.members(), rotation + i).forEach((m, c) -> shares.merge(m, c, Long::sum));
            sum += item.amountCents();
        }
        if (sum != totalCents) {
            throw new IllegalArgumentException("Items sum to " + sum + " cents, not the total " + totalCents);
        }
        return new LinkedHashMap<>(shares);
    }

    private static List<UUID> distinctSorted(List<UUID> members) {
        if (members == null || members.isEmpty()) {
            throw new IllegalArgumentException("A split needs at least one member");
        }
        if (new HashSet<>(members).size() != members.size()) {
            throw new IllegalArgumentException("A member is tagged more than once");
        }
        List<UUID> ordered = new ArrayList<>(members);
        ordered.sort(null);
        return ordered;
    }

    private static void requirePositive(long cents) {
        if (cents <= 0) {
            throw new IllegalArgumentException("Amount must be positive, got " + cents);
        }
    }
}
