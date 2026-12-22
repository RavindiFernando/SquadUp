package dev.squadup.wallet.ledger;

public enum TransactionType {
    TOPUP,
    SPEND,
    REFUND,
    REFUND_CONFIRM,
    REFUND_REVERSAL,
    RESERVE,
    CAPTURE,
    RELEASE
}
