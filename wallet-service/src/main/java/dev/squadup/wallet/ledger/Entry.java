package dev.squadup.wallet.ledger;

/** One ledger entry: positive {@code amountCents} is a debit, negative is a credit. */
public record Entry(long accountId, long amountCents) {

    public Entry {
        if (amountCents == 0) {
            throw new IllegalArgumentException("A ledger entry cannot be zero");
        }
    }

    public static Entry debit(long accountId, long cents) {
        requirePositive(cents);
        return new Entry(accountId, cents);
    }

    public static Entry credit(long accountId, long cents) {
        requirePositive(cents);
        return new Entry(accountId, -cents);
    }

    private static void requirePositive(long cents) {
        if (cents <= 0) {
            throw new IllegalArgumentException("Amount must be positive, got " + cents);
        }
    }
}
