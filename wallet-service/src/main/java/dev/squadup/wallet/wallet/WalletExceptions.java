package dev.squadup.wallet.wallet;

/** Exceptions the API maps to HTTP status codes. */
public final class WalletExceptions {

    private WalletExceptions() {
    }

    /** 404: the squad wallet, member or refund does not exist. */
    public static class NotFound extends RuntimeException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** 403: the caller is signed in but may not do this in this squad. */
    public static class Forbidden extends RuntimeException {
        public Forbidden(String message) {
            super(message);
        }
    }

    /** 409: the request conflicts with current state (closed wallet, reused idempotency key). */
    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }
}
