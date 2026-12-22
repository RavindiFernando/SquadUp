package dev.squadup.wallet.ledger;

import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * A posting would take one or more tracked balances below zero. Nothing is written: the caller
 * asks the listed members to top up first, so no debt is ever created.
 */
public class InsufficientFundsException extends RuntimeException {

    public record Shortfall(UUID memberId, AccountType accountType, long neededCents) {

        public String describe() {
            return "Member " + memberId + " needs " + Money.rupees(neededCents) + " more";
        }
    }

    private final List<Shortfall> shortfalls;

    public InsufficientFundsException(List<Shortfall> shortfalls) {
        super(shortfalls.stream().map(Shortfall::describe).collect(Collectors.joining("; ")));
        this.shortfalls = List.copyOf(shortfalls);
    }

    public List<Shortfall> shortfalls() {
        return shortfalls;
    }
}
