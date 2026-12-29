package finances.assistant;

/** A tool call that was not done. The message goes to the assistant, so that it can correct itself: it holds no amount, payee or account number, and is never logged. */
class ToolRefused extends RuntimeException {

    ToolRefused(String message) {
        super(message);
    }
}
