package dev.squadup.squad;

/** Exceptions the API maps to HTTP status codes. */
public final class SquadExceptions {

    private SquadExceptions() {
    }

    /** 401: wrong email or password. */
    public static class BadCredentials extends RuntimeException {
        public BadCredentials() {
            super("Wrong email or password");
        }
    }

    /** 403. */
    public static class Forbidden extends RuntimeException {
        public Forbidden(String message) {
            super(message);
        }
    }

    /** 404. */
    public static class NotFound extends RuntimeException {
        public NotFound(String message) {
            super(message);
        }
    }

    /** 409. */
    public static class Conflict extends RuntimeException {
        public Conflict(String message) {
            super(message);
        }
    }
}
