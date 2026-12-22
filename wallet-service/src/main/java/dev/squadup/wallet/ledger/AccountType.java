package dev.squadup.wallet.ledger;

/**
 * Ledger account types. Each type has one normal side, defined here and nowhere else.
 *
 * <p>Entry amounts are signed: positive is a debit, negative is a credit. A liability (money
 * SquadUp owes someone) grows with credits; an asset grows with debits.
 */
public enum AccountType {

    /** What the squad holds for one member: their spendable sub-balance. */
    MEMBER(NormalSide.CREDIT, true),
    /** Money reserved for one member's pending ticket purchase; not spendable until captured or released. */
    MEMBER_HOLD(NormalSide.CREDIT, true),
    /** What SquadUp owes a merchant or event organiser. */
    MERCHANT(NormalSide.CREDIT, false),
    /** Refunds sent to the gateway and not yet confirmed. */
    REFUNDS_PENDING(NormalSide.CREDIT, false),
    /** Money sitting at the payment gateway. */
    GATEWAY_CLEARING(NormalSide.DEBIT, false);

    public enum NormalSide { DEBIT, CREDIT }

    private final NormalSide normalSide;
    private final boolean balanceTracked;

    AccountType(NormalSide normalSide, boolean balanceTracked) {
        this.normalSide = normalSide;
        this.balanceTracked = balanceTracked;
    }

    public NormalSide normalSide() {
        return normalSide;
    }

    /** Whether the account has an {@code account_balances} row that must never go below zero. */
    public boolean balanceTracked() {
        return balanceTracked;
    }

    /** Converts a signed entry amount (+ debit, − credit) into the change it makes to this account's balance. */
    public long balanceDelta(long signedAmountCents) {
        return normalSide == NormalSide.DEBIT ? signedAmountCents : -signedAmountCents;
    }
}
