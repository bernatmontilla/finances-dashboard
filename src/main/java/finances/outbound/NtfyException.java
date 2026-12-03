package finances.outbound;

/**
 * Why a message to the notification channel (ntfy) was not delivered. It holds a short code and, for an answer that was not 2xx,
 * the status number: never a message, URL, token, title or body (hard rule 11).
 */
public final class NtfyException extends RuntimeException {

    /** The ways a send fails; the code is what is stored and mapped to a message. */
    public enum Reason {
        NOT_CONFIGURED("not_configured"),
        TOKEN_UNREADABLE("token_unreadable"),
        TIMEOUT("timeout"),
        UNREACHABLE("unreachable"),
        STATUS("status");

        private final String code;

        Reason(String code) {
            this.code = code;
        }

        public String code() {
            return code;
        }
    }

    private final transient Reason reason;
    private final int status;

    NtfyException(Reason reason) {
        this(reason, 0);
    }

    NtfyException(Reason reason, int status) {
        super(reason.code(), null, false, false);
        this.reason = reason;
        this.status = status;
    }

    public Reason reason() {
        return reason;
    }

    /** The HTTP status for {@link Reason#STATUS}, else 0. */
    public int status() {
        return status;
    }
}
