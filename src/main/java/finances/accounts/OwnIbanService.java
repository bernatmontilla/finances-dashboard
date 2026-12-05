package finances.accounts;

import java.time.Clock;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The owner's list of own IBANs without an account in the dashboard (issue #149, docs/decisions/149-own-ibans.md). A booked transaction
 * whose counterparty IBAN is on the list is a one-sided transfer: {@link TransferService} reads the list. The list is written only here,
 * from the owner's hand actions; no sync, import, recognition or migration writes it (hard rule 10). Nothing here logs an IBAN or a name
 * (hard rule 11).
 */
@Service
public class OwnIbanService {

    private static final Logger LOG = LoggerFactory.getLogger(OwnIbanService.class);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final TransferService transfers;
    private final TransactionTemplate inTransaction;

    public OwnIbanService(JdbcClient jdbc, Clock clock, PlatformTransactionManager transactions, TransferService transfers) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.transfers = transfers;
        this.inTransaction = new TransactionTemplate(transactions);
    }

    /** The entries in id order. */
    public List<OwnIban> list() {
        Set<String> accountIbans = new HashSet<>();
        jdbc.sql("select iban from account where iban is not null").query((RowCallbackHandler) rs -> accountIbans.add(FixedCostService.compactIban(rs.getString(1))));
        return jdbc.sql("select id, iban, name, scope from own_iban order by id")
                .query((rs, n) -> new OwnIban(rs.getLong("id"), rs.getString("iban"), rs.getString("name"), Scope.parse(rs.getString("scope")),
                        accountIbans.contains(rs.getString("iban"))))
                .list();
    }

    /** Every entry as stored, in id order (the data export, issue #234); "is an account now" is worked out, so it is not here. */
    public List<StoredOwnIban> storedEntries() {
        return jdbc.sql("select id, iban, name, scope, created_at from own_iban order by id")
                .query((rs, n) -> new StoredOwnIban(rs.getLong("id"), rs.getString("iban"), rs.getString("name"), Scope.parse(rs.getString("scope")),
                        Instant.parse(rs.getString("created_at"))))
                .list();
    }

    /**
     * Adds an entry and recognises transfers again, so the change shows at once. Spaces and case of the IBAN do not matter.
     *
     * @throws OwnIbanException {@code IBAN_INVALID}, {@code IBAN_TAKEN}, {@code ACCOUNT_IBAN} (an account in the dashboard, archived ones
     *         included, has it), {@code NAME_EMPTY}, {@code NAME_TOO_LONG}, {@code SCOPE_INVALID}
     */
    public synchronized OwnIban add(String iban, String name, Scope scope) {
        String clean;
        try {
            clean = AccountService.cleanIban(iban);
        } catch (AccountException e) {
            throw new OwnIbanException(OwnIbanException.Reason.IBAN_INVALID);
        }
        if (clean == null) {
            throw new OwnIbanException(OwnIbanException.Reason.IBAN_INVALID);
        }
        String cleanName = cleanName(name);
        requireScope(scope);
        boolean account = jdbc.sql("select iban from account where iban is not null").query((rs, n) -> FixedCostService.compactIban(rs.getString(1))).list()
                .contains(clean);
        if (account) {
            throw new OwnIbanException(OwnIbanException.Reason.ACCOUNT_IBAN);
        }
        if (jdbc.sql("select count(*) from own_iban where iban = ?").param(clean).query(Integer.class).single() > 0) {
            throw new OwnIbanException(OwnIbanException.Reason.IBAN_TAKEN);
        }
        String now = Instant.now(clock).toString();
        try {
            inTransaction.executeWithoutResult(status -> jdbc.sql("insert into own_iban (iban, name, scope, created_at) values (?, ?, ?, ?)")
                    .params(clean, cleanName, scope.code(), now).update());
        } catch (DataIntegrityViolationException e) {
            throw new OwnIbanException(OwnIbanException.Reason.IBAN_TAKEN);
        }
        LOG.info("Added an own IBAN");
        transfers.recognise();
        return list().stream().filter(entry -> entry.iban().equals(clean)).findFirst().orElseThrow();
    }

    private static String cleanName(String name) {
        String cleanName = name == null ? "" : name.strip();
        if (cleanName.isEmpty()) {
            throw new OwnIbanException(OwnIbanException.Reason.NAME_EMPTY);
        }
        if (cleanName.length() > 100) {
            throw new OwnIbanException(OwnIbanException.Reason.NAME_TOO_LONG);
        }
        return cleanName;
    }

    private static void requireScope(Scope scope) {
        if (scope == null) {
            throw new OwnIbanException(OwnIbanException.Reason.SCOPE_INVALID);
        }
    }

    /**
     * Changes the name and the scope of an entry in place, as removing it and adding it again would, without the gap in between and without
     * touching the IBAN (issue #237). Transfers are recognised again when the scope changed, because the scope decides what is income. A
     * change that changes nothing stores nothing.
     *
     * @throws OwnIbanException {@code NOT_FOUND}, {@code NAME_EMPTY}, {@code NAME_TOO_LONG}, {@code SCOPE_INVALID}
     */
    public synchronized OwnIban update(long id, String name, Scope scope) {
        String cleanName = cleanName(name);
        requireScope(scope);
        OwnIban current = list().stream().filter(entry -> entry.id() == id).findFirst()
                .orElseThrow(() -> new OwnIbanException(OwnIbanException.Reason.NOT_FOUND));
        if (current.name().equals(cleanName) && current.scope() == scope) {
            return current;
        }
        inTransaction.executeWithoutResult(status -> jdbc.sql("update own_iban set name = ?, scope = ? where id = ?")
                .params(cleanName, scope.code(), id).update());
        LOG.info("Changed an own IBAN");
        if (current.scope() != scope) {
            transfers.recognise();
        }
        return list().stream().filter(entry -> entry.id() == id).findFirst().orElseThrow();
    }

    /**
     * Removes an entry and recognises transfers again: the rows that named it are no transfers any more, except the ones the owner decided
     * about.
     *
     * @throws OwnIbanException {@code NOT_FOUND}
     */
    public synchronized void remove(long id) {
        int removed = inTransaction.execute(status -> jdbc.sql("delete from own_iban where id = ?").param(id).update());
        if (removed == 0) {
            throw new OwnIbanException(OwnIbanException.Reason.NOT_FOUND);
        }
        LOG.info("Removed an own IBAN");
        transfers.recognise();
    }
}
