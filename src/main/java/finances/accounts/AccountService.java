package finances.accounts;

import static finances.data.VisitMemory.once;

import finances.money.Money;
import finances.money.Regional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Accounts and the balances typed in for manual accounts. Nothing here deletes an account:
 * archiving hides it and keeps its history. Nothing is logged: names, IBANs and amounts are the
 * owner's data (AGENTS.md, hard rule 11).
 */
@Service
public class AccountService {

    static final int MAX_NAME_LENGTH = 100;
    /** The name of the one account that holds the expenses of the private-expenses source (issue #117). */
    public static final String BOOKKEEPING_ACCOUNT_NAME = "Private expenses (bookkeeping)";
    /** Format only, no check digits: the fictional IBANs of the tests are not real ones either. */
    private static final Pattern IBAN = Pattern.compile("[A-Z]{2}[0-9]{2}[A-Z0-9]{10,30}");

    /**
     * True for a balance {@code c} that waits for the bank: typed or imported before the bank last reported on the account it feeds, for a day the
     * bank has not reached. The bank's figure is the account's balance then, though its date is earlier. The row stays in the history and is an
     * ordinary earlier day once the bank gets there.
     */
    private static final String AHEAD_OF_THE_BANK = """
            (c.as_of_basis is null
             and exists (select 1 from account fed where fed.id = c.account_id and fed.source = 'bank')
             and exists (select 1 from balance later
                         where later.account_id = c.account_id and later.as_of_basis is not null and later.id > c.id)
             and not exists (select 1 from balance reached
                             where reached.account_id = c.account_id and reached.as_of_basis is not null
                               and reached.balance_date >= c.balance_date))
            """;

    private static final String LATEST_BALANCE_JOIN = """
            left join balance b on b.id = (
                select c.id from balance c where c.account_id = a.id and not %s
                order by c.balance_date desc, c.id desc limit 1)
            """.formatted(AHEAD_OF_THE_BANK);

    private final JdbcClient jdbc;
    private final Clock clock;

    public AccountService(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    /** The owner's time zone, for showing a moment (stored in UTC) as a calendar day. */
    public java.time.ZoneId zone() {
        return clock.getZone();
    }

    /** Today, as the owner's calendar has it: the newest date a balance may be from. */
    public LocalDate today() {
        return LocalDate.now(clock);
    }

    // ----- accounts

    @Transactional
    public Account addManual(String name, Scope scope, Kind kind, String iban) {
        return add(name, scope, kind, iban, Source.MANUAL);
    }

    /** A new account fed by CSV files (issue #9): its balance is typed in or comes from an imported file. */
    @Transactional
    public Account addCsv(String name, Scope scope, Kind kind, String iban) {
        return add(name, scope, kind, iban, Source.CSV);
    }

    /** An account created from a bank link, after the owner confirmed it: its source is {@code bank}. */
    @Transactional
    public Account addFromBank(String name, Scope scope, Kind kind, String iban) {
        return insert(name, scope, kind, iban, Source.BANK);
    }

    /**
     * The one account of the private-expenses source (issue #117), created when there is none: scope private, kind current, no IBAN,
     * never archived, holding no balance. Only the private-expenses service calls this, with the first valid answer it applies.
     */
    @Transactional
    public Account ensureBookkeepingAccount() {
        Optional<Account> existing = bookkeepingAccount();
        if (existing.isPresent()) {
            return existing.get();
        }
        return insert(Regional.language().text("builtin.account.bookkeeping"), Scope.PRIVATE, Kind.CURRENT, null, Source.BOOKKEEPING);
    }

    /**
     * Gives the account of the private-expenses source another name (issue #174). Its scope, kind, IBAN, archive state and source never
     * change by hand, so the name is the only thing written; its transactions, notes and categories stay.
     *
     * @throws AccountException {@code NOT_FOUND}, {@code NOT_BOOKKEEPING} (any other account is changed with {@link #update}),
     *         {@code NAME_REQUIRED}, {@code NAME_TOO_LONG}
     */
    @Transactional
    public Account renameBookkeeping(long id, String name) {
        Account current = get(id);
        if (current.source() != Source.BOOKKEEPING) {
            throw new AccountException(AccountException.Reason.NOT_BOOKKEEPING);
        }
        jdbc.sql("update account set name = ? where id = ? and source = 'bookkeeping'").params(cleanName(name), id).update();
        return get(id);
    }

    /** The account of the private-expenses source, or empty while no answer has been applied. */
    public Optional<Account> bookkeepingAccount() {
        return once(() -> jdbc.sql("select id, name, scope, kind, source, iban, archived from account where source = 'bookkeeping'")
                .query(AccountService::account)
                .optional(), this, "bookkeepingAccount");
    }

    /** Only the sources that need no bank connection can be chosen; a bank account comes from the sync. */
    @Transactional
    public Account add(String name, Scope scope, Kind kind, String iban, Source source) {
        if (source != Source.MANUAL && source != Source.CSV) {
            throw new AccountException(AccountException.Reason.INVALID_SOURCE);
        }
        requireNotAnOwnIbanEntry(cleanIban(iban));
        return insert(name, scope, kind, iban, source);
    }

    private Account insert(String name, Scope scope, Kind kind, String iban, Source source) {
        String cleanName = cleanName(name);
        String cleanIban = cleanIban(iban);
        requireIbanFree(cleanIban, -1);
        KeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.sql("insert into account (name, scope, kind, source, iban, created_at, currency) "
                    + "values (?, ?, ?, ?, ?, ?, ?)")
                    .params(cleanName, scope.code(), kind.code(), source.code(), cleanIban, Instant.now(clock).toString(), Regional.currency())
                    .update(key);
        } catch (DataIntegrityViolationException e) {
            throw new AccountException(AccountException.Reason.IBAN_DUPLICATE);
        }
        return get(key.getKey().longValue());
    }

    @Transactional
    public Account update(long id, String name, Scope scope, Kind kind, String iban) {
        Account current = get(id);
        requireNotBookkeeping(current);
        String cleanName = cleanName(name);
        String cleanIban = cleanIban(iban);
        requireIbanFree(cleanIban, id);
        // An IBAN the account has already stays whatever the list says: only a new one is looked up (a bank link may have given it, issue #236).
        if (cleanIban != null && !cleanIban.equals(current.iban())) {
            requireNotAnOwnIbanEntry(cleanIban);
        }
        // A saved balance means "owed" for a debt and "held" for anything else: moving an account across
        // that line would silently turn a debt into an asset (or the reverse), so it is refused.
        if ((kind == Kind.DEBT) != (current.kind() == Kind.DEBT) && hasBalance(id)) {
            throw new AccountException(AccountException.Reason.KIND_CHANGE_HAS_BALANCES);
        }
        // The amount put in (issue #124) only means something on an investment account: its entries would silently stop counting.
        if (current.kind() == Kind.INVESTMENT && kind != Kind.INVESTMENT && hasFlows(id)) {
            throw new AccountException(AccountException.Reason.KIND_CHANGE_HAS_PUT_IN);
        }
        // The kind and terms of a debt (issue #125) only mean something on a debt account: they would silently stop counting, and the export
        // would list a debt for an account that is none.
        if (current.kind() == Kind.DEBT && kind != Kind.DEBT && hasTerms(id)) {
            throw new AccountException(AccountException.Reason.KIND_CHANGE_HAS_TERMS);
        }
        // A goal (issue #126) only lives on a savings or investment account: a goal that is not reached would silently stop meaning anything.
        if (kind != Kind.SAVINGS && kind != Kind.INVESTMENT && hasOpenGoals(id)) {
            throw new AccountException(AccountException.Reason.KIND_CHANGE_HAS_GOALS);
        }
        try {
            jdbc.sql("update account set name = ?, scope = ?, kind = ?, iban = ? where id = ?")
                    .params(cleanName, scope.code(), kind.code(), cleanIban, id)
                    .update();
            if (scope != current.scope()) {
                // The category rules read the account's scope (issue #269): the rows they looked at are looked at again, as for a changed
                // counterparty (#143, #271). Only rules_checked is written, never the owner's choice (hard rule 10).
                jdbc.sql("update transactions as t set rules_checked = 0 where t.account_id = ? and t.rules_checked = 1 and "
                                + TransactionService.RULES_MAY_RESET_WHERE)
                        .params(id)
                        .update();
            }
        } catch (DataIntegrityViolationException e) {
            throw new AccountException(AccountException.Reason.IBAN_DUPLICATE);
        }
        return get(id);
    }

    /**
     * Makes an existing account one that a bank feeds: its source becomes {@code bank}. Its history, balances
     * and notes stay. Refused for an archived account and for one that already has a bank link.
     */
    @Transactional
    public Account attachToBank(long id) {
        Account account = get(id);
        requireNotBookkeeping(account);
        if (account.archived()) {
            throw new AccountException(AccountException.Reason.ARCHIVED);
        }
        if (account.source() == Source.BANK) {
            throw new AccountException(AccountException.Reason.ALREADY_BANK);
        }
        jdbc.sql("update account set source = ? where id = ?").params(Source.BANK.code(), id).update();
        return get(id);
    }

    /** Unlinking a bank: the account and all its history stay and it becomes a manual account. */
    @Transactional
    public void detachFromBank(long id) {
        jdbc.sql("update account set source = ? where id = ? and source = ?")
                .params(Source.MANUAL.code(), id, Source.BANK.code())
                .update();
    }

    /**
     * Hides the account from the overview; its balances (and later its transactions) stay. The day is stored (issue #328), so past net worth
     * can count the account as it was until then; an account that was archived already keeps the date it has (none, for one archived before
     * the date was stored: no date is guessed).
     */
    @Transactional
    public void archive(long id) {
        requireNotBookkeeping(get(id));
        jdbc.sql("update account set archived = 1, archived_on = case when archived = 0 then ? else archived_on end where id = ?")
                .params(today().toString(), id).update();
    }

    @Transactional
    public void unarchive(long id) {
        requireNotBookkeeping(get(id));
        jdbc.sql("update account set archived = 0, archived_on = null where id = ?").param(id).update();
    }

    /** The day each archived account was archived, for the ones that have it (issue #328); an account archived before the date was stored is not in the map. */
    public Map<Long, LocalDate> archiveDates() {
        Map<Long, LocalDate> dates = new HashMap<>();
        jdbc.sql("select id, archived_on from account where archived = 1 and archived_on is not null")
                .query(rs -> {
                    dates.put(rs.getLong("id"), LocalDate.parse(rs.getString("archived_on")));
                });
        return dates;
    }

    public Optional<Account> find(long id) {
        return once(() -> jdbc.sql("select id, name, scope, kind, source, iban, archived from account where id = ?")
                .param(id)
                .query(AccountService::account)
                .optional(), this, "find", id);
    }

    public Account get(long id) {
        return find(id).orElseThrow(() -> new AccountException(AccountException.Reason.NOT_FOUND));
    }

    /**
     * Active or archived accounts with their latest balance, by scope, then kind, then name. The account of the private-expenses source
     * (issue #117) is never in it: it holds no balance, so it belongs in no headline, group, freshness list or fixed cost; a page that
     * names transactions adds {@link #bookkeepingAccount()} where it needs it.
     */
    public List<AccountSummary> list(boolean archived) {
        return once(() -> read(archived), this, "list", archived);
    }

    private List<AccountSummary> read(boolean archived) {
        return jdbc.sql("""
                        select a.id, a.name, a.scope, a.kind, a.source, a.iban, a.archived,
                               b.id as balance_id, b.account_id, b.amount_cents, b.currency, b.balance_date, b.entered_at
                        from account a
                        """ + LATEST_BALANCE_JOIN + """
                        where a.archived = ? and a.source <> 'bookkeeping'
                        """)
                .param(archived ? 1 : 0)
                .query((rs, row) -> new AccountSummary(account(rs, row), rs.getObject("balance_id") == null
                        ? Optional.empty()
                        : Optional.of(balance(rs, "balance_id"))))
                .list()
                .stream()
                .sorted(Comparator.comparing((AccountSummary s) -> s.account().scope())
                        .thenComparing(s -> s.account().kind())
                        .thenComparing(s -> s.account().name().toLowerCase(Locale.ROOT))
                        .thenComparingLong(s -> s.account().id()))
                .toList();
    }

    /**
     * Every account a transaction can be on, for a page that names or filters transactions: the active ones, the archived ones and the
     * account of the private-expenses source (issue #117), which {@link #list} leaves out because it holds no balance.
     */
    public List<Account> everyAccount() {
        List<Account> every = new java.util.ArrayList<>(list(false).stream().map(AccountSummary::account).toList());
        every.addAll(list(true).stream().map(AccountSummary::account).toList());
        bookkeepingAccount().ifPresent(every::add);
        return every;
    }

    // ----- balances

    /**
     * The account's balance first, the same one the lists show; then newest date first, and among the same date the last typed first. A balance
     * {@link #AHEAD_OF_THE_BANK} comes right after the bank's newest one.
     */
    public List<BalanceEntry> history(long accountId) {
        get(accountId);
        return jdbc.sql("""
                        with days as (
                            select c.*, %s as ahead from balance c where c.account_id = ?)
                        select id, account_id, amount_cents, currency, balance_date, entered_at from days
                        order by case when ahead then (select max(balance_date) from days where as_of_basis is not null) else balance_date end desc,
                                 ahead, balance_date desc, id desc
                        """.formatted(AHEAD_OF_THE_BANK))
                .param(accountId)
                .query((rs, row) -> balance(rs, "id"))
                .list();
    }

    /**
     * One balance per day, oldest day first, for the chart of the account (issue #123): of the rows of a day the one {@link #history}
     * lists first (the highest id, a typed, imported or bank row alike), the same rule as the latest balance; a day {@link #AHEAD_OF_THE_BANK}
     * is left out until the bank gets there. An archived account keeps its days.
     */
    public List<BalanceEntry> dailyHistory(long accountId) {
        get(accountId);
        return jdbc.sql("""
                        select c.id, c.account_id, c.amount_cents, c.currency, c.balance_date, c.entered_at
                        from balance c
                        where c.account_id = ? and c.id = (
                            select max(id) from balance where account_id = c.account_id and balance_date = c.balance_date)
                          and not %s
                        order by c.balance_date
                        """.formatted(AHEAD_OF_THE_BANK))
                .param(accountId)
                .query((rs, row) -> balance(rs, "id"))
                .list();
    }

    /**
     * Keeps one bank balance per account per day for the days before {@code before}: of several rows a bank brought for the same day it
     * deletes all but the last. Only rows a bank reported, of an account a bank feeds now, are ever deleted; what was typed in, corrected or imported
     * ({@code as_of_basis} empty) is not touched (hard rule 10). A row stored before migration 26 (id up to {@code balance_thinning_floor}) is
     * never deleted either: until then a correction kept the bank columns, so a corrected row could not be told from a bank row.
     * Returns how many rows were deleted. Logs nothing.
     */
    @Transactional
    public int thinBankBalances(LocalDate before) {
        return jdbc.sql("""
                        delete from balance
                        where as_of_basis is not null and balance_date < ?
                          and id > (select balance_id from balance_thinning_floor)
                          and account_id in (select id from account where source = 'bank')
                          and exists (select 1 from balance later
                                      where later.account_id = balance.account_id and later.balance_date = balance.balance_date
                                        and later.as_of_basis is not null and later.id > balance.id)
                        """)
                .param(before.toString())
                .update();
    }

    /**
     * Every balance row in {@code id} order, {@code limit} at a time, the ones after {@code afterId} (null: from the start); for the export
     * (issue #163), which writes one batch before it reads the next.
     */
    public List<StoredBalance> balanceBatch(Long afterId, int limit) {
        return jdbc.sql("""
                        select id, account_id, amount_cents, currency, balance_date, entered_at, balance_type, as_of, as_of_basis
                        from balance where id > ? order by id limit ?
                        """)
                .params(afterId == null ? 0L : afterId, limit)
                .query((rs, row) -> new StoredBalance(
                        rs.getLong("id"),
                        rs.getLong("account_id"),
                        Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                        LocalDate.parse(rs.getString("balance_date")),
                        Instant.parse(rs.getString("entered_at")),
                        rs.getString("balance_type"),
                        rs.getString("as_of") == null ? null : Instant.parse(rs.getString("as_of")),
                        rs.getString("as_of_basis") == null ? null : AsOfBasis.parse(rs.getString("as_of_basis"))))
                .list();
    }

    public BalanceEntry getEntry(long accountId, long entryId) {
        return jdbc.sql("""
                        select id, account_id, amount_cents, currency, balance_date, entered_at
                        from balance where id = ? and account_id = ?
                        """)
                .params(entryId, accountId)
                .query((rs, row) -> balance(rs, "id"))
                .optional()
                .orElseThrow(() -> new AccountException(AccountException.Reason.NOT_FOUND));
    }

    @Transactional
    public BalanceEntry addBalance(long accountId, Money amount, LocalDate date) {
        Account account = requireEditable(accountId);
        checkBalance(account, amount, date);
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at) values (?, ?, ?, ?, ?)")
                .params(accountId, amount.cents(), amount.currency(), date.toString(), Instant.now(clock).toString())
                .update(key);
        return getEntry(accountId, key.getKey().longValue());
    }

    /**
     * Stores a balance a bank reported, with its type and how old the bank says it is. Only the sync calls
     * this. A debt is stored as the amount owed, whatever sign the bank gave it. A balance equal to the
     * newest bank balance of the account (same type, amount and bank timestamp) is not stored again, unless a balance was typed since
     * for that day or a later one: then the bank has said it anew, and its figure counts again.
     * Returns whether a row was added.
     *
     * @param date the day the balance is from: the day of the bank's timestamp or its reference date, else the day of the fetch
     * @param asOf the bank's timestamp, or the moment of the fetch when the bank gave none
     * @param basis how {@code asOf} is known
     */
    @Transactional
    public boolean addBankBalance(long accountId, Money amount, LocalDate date, String type, Instant asOf, AsOfBasis basis) {
        Account account = get(accountId);
        requireNotBookkeeping(account);
        Money stored = account.kind() == Kind.DEBT && amount.isNegative() ? amount.negate() : amount;
        LocalDate day = date.isAfter(today()) ? today() : date;
        if (basis != AsOfBasis.FETCHED) {
            Optional<BankBalanceInfo> newest = latestBankBalanceRow(accountId);
            if (newest.isPresent() && newest.get().type().equals(type) && newest.get().basis() == basis
                    && newest.get().amount().equals(stored) && newest.get().date().equals(day)
                    && java.util.Objects.equals(newest.get().asOf(), basis == AsOfBasis.BANK_TIME ? asOf : null)
                    && !typedSinceTheBank(accountId, day)) {
                return false;
            }
        }
        jdbc.sql("""
                        insert into balance (account_id, amount_cents, currency, balance_date, entered_at, balance_type, as_of, as_of_basis)
                        values (?, ?, ?, ?, ?, ?, ?, ?)
                        """)
                .params(accountId, stored.cents(), stored.currency(), day.toString(), Instant.now(clock).toString(), type,
                        basis == AsOfBasis.BANK_DATE ? null : asOf.toString(), basis.code())
                .update();
        return true;
    }

    private boolean typedSinceTheBank(long accountId, LocalDate day) {
        return jdbc.sql("""
                        select exists (select 1 from balance where account_id = ? and as_of_basis is null and balance_date >= ?
                                       and id > (select max(id) from balance where account_id = ? and as_of_basis is not null))
                        """)
                .params(accountId, day.toString(), accountId)
                .query(Boolean.class).single();
    }

    /** The newest balance a bank reported for the account, with its type and how its age is known. */
    public Optional<BankBalanceInfo> latestBankBalance(long accountId) {
        return latestBankBalanceRow(accountId);
    }

    /** The newest bank balance of every account that has one, by account id (one query, for the lists). */
    public java.util.Map<Long, BankBalanceInfo> latestBankBalances() {
        java.util.Map<Long, BankBalanceInfo> latest = new java.util.HashMap<>();
        jdbc.sql("""
                        select b.account_id, b.amount_cents, b.currency, b.balance_date, b.balance_type, b.as_of, b.as_of_basis
                        from balance b
                        where b.as_of_basis is not null and b.id = (
                            select id from balance where account_id = b.account_id and as_of_basis is not null
                            order by balance_date desc, id desc limit 1)
                        """)
                .query((rs, row) -> {
                    latest.put(rs.getLong("account_id"), new BankBalanceInfo(
                            Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                            LocalDate.parse(rs.getString("balance_date")),
                            rs.getString("balance_type"),
                            rs.getString("as_of") == null ? null : Instant.parse(rs.getString("as_of")),
                            AsOfBasis.parse(rs.getString("as_of_basis"))));
                    return null;
                })
                .list();
        return latest;
    }

    private Optional<BankBalanceInfo> latestBankBalanceRow(long accountId) {
        return jdbc.sql("""
                        select amount_cents, currency, balance_date, balance_type, as_of, as_of_basis
                        from balance where account_id = ? and as_of_basis is not null
                        order by balance_date desc, id desc limit 1
                        """)
                .param(accountId)
                .query((rs, row) -> new BankBalanceInfo(
                        Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                        LocalDate.parse(rs.getString("balance_date")),
                        rs.getString("balance_type"),
                        rs.getString("as_of") == null ? null : Instant.parse(rs.getString("as_of")),
                        AsOfBasis.parse(rs.getString("as_of_basis"))))
                .optional();
    }

    @Transactional
    public BalanceEntry correctBalance(long accountId, long entryId, Money amount, LocalDate date) {
        Account account = requireEditable(accountId);
        BalanceEntry before = getEntry(accountId, entryId);
        checkBalance(account, amount, date);
        // A day an import made, moved to another date by the owner, is gone from its old date for good: the same file again does not
        // bring it back (hard rule 10, issue #534).
        boolean moved = !before.date().equals(date) && mayHaveBeenImported(account, entryId);
        // What the owner corrects is theirs from then on: it no longer counts as something a bank reported (hard rule 10), so thinning
        // (issue #123) and the bank figures never take it for a bank row.
        jdbc.sql("""
                        update balance set amount_cents = ?, currency = ?, balance_date = ?, balance_type = null, as_of = null, as_of_basis = null, imported = 0
                        where id = ? and account_id = ?
                        """)
                .params(amount.cents(), amount.currency(), date.toString(), entryId, accountId)
                .update();
        if (moved) {
            rememberRemovedImportDay(accountId, before.date());
        }
        return getEntry(accountId, entryId);
    }

    @Transactional
    public void removeBalance(long accountId, long entryId) {
        Account account = requireEditable(accountId);
        BalanceEntry entry = getEntry(accountId, entryId);
        // A day a CSV import made and the owner removes is remembered, so the same file again does not bring it back (issue #534). On a CSV
        // account a row without a bank mark counts, whoever made it: a row an earlier version imported carries no mark and looks like a typed
        // one. The record only stops imports; the owner can still type a balance on that date.
        boolean imported = mayHaveBeenImported(account, entryId);
        jdbc.sql("delete from balance where id = ? and account_id = ?").params(entryId, accountId).update();
        if (imported) {
            rememberRemovedImportDay(accountId, entry.date());
        }
    }

    /** True for a row a CSV import made: marked, or on a CSV account without a bank mark (an import before the mark existed). */
    private boolean mayHaveBeenImported(Account account, long entryId) {
        return jdbc.sql("select imported = 1 or (as_of_basis is null and ?) from balance where id = ? and account_id = ?")
                .params(account.source() == Source.CSV, entryId, account.id())
                .query(Boolean.class).single();
    }

    private void rememberRemovedImportDay(long accountId, LocalDate date) {
        jdbc.sql("insert or ignore into balance_import_removal (account_id, balance_date, removed_at) values (?, ?, ?)")
                .params(accountId, date.toString(), Instant.now(clock).toString())
                .update();
    }

    /** The balance a CSV file ended with, as one day: see {@link #recordImportedBalances(long, List)}. */
    @Transactional
    public ImportedBalance recordImportedBalance(long accountId, Money amount, LocalDate date) {
        return recordImportedBalances(accountId, List.of(new ImportedBalances.Day(amount, date))).newest();
    }

    /**
     * Records the end-of-day balances of a CSV file (the balance-after column), oldest day first, as more entries in the
     * history. A day is added only when the history has no entry on that date, whoever made it, so nothing the owner typed
     * or corrected is changed or removed, importing the same file again adds nothing, and a file that overlaps an earlier
     * one adds only the new days. An older day may fill in behind a newer typed balance: the latest balance stays the
     * latest. When any day is in the future, or negative on a debt, none is stored.
     *
     * @param days at least one day, oldest first, each date once
     */
    @Transactional
    public ImportedBalances recordImportedBalances(long accountId, List<ImportedBalances.Day> days) {
        Account account = get(accountId);
        if (account.source() != Source.CSV) {
            throw new AccountException(AccountException.Reason.NOT_CSV);
        }
        if (account.archived()) {
            throw new AccountException(AccountException.Reason.ARCHIVED);
        }
        LocalDate today = today();
        boolean debt = account.kind() == Kind.DEBT;
        if (days.stream().anyMatch(d -> d.date().isAfter(today) || (debt && d.amount().isNegative()))) {
            return new ImportedBalances(ImportedBalance.REFUSED, 0, 0);
        }
        // What the history holds per date: the amounts, and the id and mark of every row (an imported row is the only kind that may be replaced).
        record Row(long id, long cents, boolean imported) {
        }
        Map<String, List<Row>> existing = new HashMap<>();
        jdbc.sql("select id, balance_date, amount_cents, imported from balance where account_id = ?")
                .param(accountId)
                .query((rs, n) -> {
                    existing.computeIfAbsent(rs.getString(2), k -> new ArrayList<>()).add(new Row(rs.getLong(1), rs.getLong(3), rs.getInt(4) == 1));
                    return 0;
                })
                .list();
        Set<String> removed = new HashSet<>(jdbc.sql("select balance_date from balance_import_removal where account_id = ?")
                .param(accountId).query(String.class).list());
        String entered = Instant.now(clock).toString();
        int added = 0;
        int kept = 0;
        int completed = 0;
        int gone = 0;
        ImportedBalance newest = ImportedBalance.UPDATED;
        for (int i = 0; i < days.size(); i++) {
            ImportedBalances.Day day = days.get(i);
            List<Row> there = existing.get(day.date().toString());
            boolean last = i == days.size() - 1;
            if (there == null && removed.contains(day.date().toString())) {
                // The owner removed what an earlier import stored for this date (issue #534): it stays removed.
                gone++;
                if (last) {
                    newest = ImportedBalance.REMOVED;
                }
            } else if (there == null) {
                jdbc.sql("insert into balance (account_id, amount_cents, currency, balance_date, entered_at, imported) values (?, ?, ?, ?, ?, 1)")
                        .params(accountId, day.amount().cents(), day.amount().currency(), day.date().toString(), entered)
                        .update();
                added++;
            } else if (there.stream().anyMatch(r -> r.cents() == day.amount().cents())) {
                kept++;
                if (last) {
                    newest = ImportedBalance.UNCHANGED;
                }
            } else if (!day.partial() && there.stream().allMatch(Row::imported)) {
                // Only imported rows are on this date and the file holds the whole day: its end-of-day value is the day's (issue #533).
                long id = there.stream().mapToLong(Row::id).max().orElseThrow();
                jdbc.sql("update balance set amount_cents = ?, entered_at = ? where id = ? and account_id = ? and imported = 1")
                        .params(day.amount().cents(), entered, id, accountId)
                        .update();
                completed++;
            } else {
                kept++;
                if (last) {
                    newest = ImportedBalance.OLDER;
                }
            }
        }
        return new ImportedBalances(newest, added, kept, completed, gone);
    }

    // ----- rules

    /** A balance can be typed in for an account that is not fed by a bank: a manual one or a CSV one. */
    private Account requireEditable(long accountId) {
        Account account = get(accountId);
        requireNotBookkeeping(account);
        if (account.source() == Source.BANK) {
            throw new AccountException(AccountException.Reason.NOT_MANUAL);
        }
        if (account.archived()) {
            throw new AccountException(AccountException.Reason.ARCHIVED);
        }
        return account;
    }

    /** Nothing about the account of the private-expenses source is changed by hand (issue #117). */
    private static void requireNotBookkeeping(Account account) {
        if (account.source() == Source.BOOKKEEPING) {
            throw new AccountException(AccountException.Reason.BOOKKEEPING);
        }
    }

    private void checkBalance(Account account, Money amount, LocalDate date) {
        if (date == null) {
            throw new AccountException(AccountException.Reason.DATE_REQUIRED);
        }
        if (date.isAfter(today())) {
            throw new AccountException(AccountException.Reason.DATE_IN_FUTURE);
        }
        if (account.kind() == Kind.DEBT && amount.isNegative()) {
            throw new AccountException(AccountException.Reason.DEBT_NEGATIVE);
        }
    }

    private boolean hasBalance(long accountId) {
        return jdbc.sql("select count(*) from balance where account_id = ?")
                .param(accountId)
                .query(Integer.class)
                .single() > 0;
    }

    private boolean hasTerms(long accountId) {
        return jdbc.sql("select count(*) from debt where account_id = ?")
                .param(accountId)
                .query(Integer.class)
                .single() > 0;
    }

    private boolean hasOpenGoals(long accountId) {
        return jdbc.sql("select count(*) from savings_goal where account_id = ? and status <> 'reached'")
                .param(accountId)
                .query(Integer.class)
                .single() > 0;
    }

    private boolean hasFlows(long accountId) {
        return jdbc.sql("select count(*) from investment_flow where account_id = ?")
                .param(accountId)
                .query(Integer.class)
                .single() > 0;
    }

    private void requireIbanFree(String iban, long exceptAccountId) {
        if (iban == null) {
            return;
        }
        int taken = jdbc.sql("select count(*) from account where iban = ? and id <> ?")
                .params(iban, exceptAccountId)
                .query(Integer.class)
                .single();
        if (taken > 0) {
            throw new AccountException(AccountException.Reason.IBAN_DUPLICATE);
        }
    }

    /**
     * The owner's list of own IBANs without an account (issue #149) holds this IBAN: refused, so that one IBAN is never an entry and an
     * account at once (issue #236, docs/decisions/236-account-form-and-own-ibans.md). Only the hand actions ask; a bank link never does,
     * because the bank says what its accounts are.
     */
    private void requireNotAnOwnIbanEntry(String iban) {
        if (iban == null) {
            return;
        }
        // A database that is not migrated to the list yet (a restored older backup, read before its migration, issue #12) has no table and so no entry.
        boolean hasList = jdbc.sql("select count(*) from sqlite_master where type = 'table' and name = 'own_iban'").query(Integer.class).single() > 0;
        if (hasList && jdbc.sql("select count(*) from own_iban where iban = ?").param(iban).query(Integer.class).single() > 0) {
            throw new AccountException(AccountException.Reason.IBAN_OWN_ENTRY);
        }
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            throw new AccountException(AccountException.Reason.NAME_REQUIRED);
        }
        if (clean.length() > MAX_NAME_LENGTH) {
            throw new AccountException(AccountException.Reason.NAME_TOO_LONG);
        }
        return clean;
    }

    /** Whether an IBAN would be accepted (format only), so that a caller can leave an odd one out instead of failing. */
    public static boolean isValidIban(String iban) {
        return iban != null && IBAN.matcher(iban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT)).matches();
    }

    /** No IBAN is fine (null). Spaces and case do not matter; what is stored is the compact upper-case form. */
    static String cleanIban(String iban) {
        if (iban == null || iban.isBlank()) {
            return null;
        }
        String clean = iban.replaceAll("\\s+", "").toUpperCase(Locale.ROOT);
        if (!IBAN.matcher(clean).matches()) {
            throw new AccountException(AccountException.Reason.IBAN_INVALID);
        }
        return clean;
    }

    // ----- rows

    private static Account account(ResultSet rs, int row) throws SQLException {
        return new Account(
                rs.getLong("id"),
                rs.getString("name"),
                Scope.parse(rs.getString("scope")),
                Kind.parse(rs.getString("kind")),
                Source.parse(rs.getString("source")),
                rs.getString("iban"),
                rs.getInt("archived") == 1);
    }

    private static BalanceEntry balance(ResultSet rs, String idColumn) throws SQLException {
        return new BalanceEntry(
                rs.getLong(idColumn),
                rs.getLong("account_id"),
                Money.of(rs.getLong("amount_cents"), rs.getString("currency")),
                LocalDate.parse(rs.getString("balance_date")),
                Instant.parse(rs.getString("entered_at")));
    }
}
