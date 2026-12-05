package finances.accounts;

import java.time.Instant;

/** An own-IBAN entry as stored, with when it was entered (the data export, issue #234). */
public record StoredOwnIban(long id, String iban, String name, Scope scope, Instant createdAt) {
}
