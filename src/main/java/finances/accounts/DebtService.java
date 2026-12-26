package finances.accounts;

import finances.money.DebtSchedule;
import finances.money.Money;
import finances.money.Regional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The terms of a debt (issue #125): its kind and the history of its interest rate and monthly payment, entered by hand and nothing
 * else. This is the only writer of {@code debt} and {@code debt_terms}; no sync, import, restore or migration adds, changes or removes a
 * row (hard rule 10). It is also the only writer of the lender and of the payments linked to transactions (issue #287): {@code
 * debt_lender}, {@code debt_link} and {@code debt_link_rejection}, written from the owner's forms only. What the terms mean for the balance is worked out in {@code finances.money.DebtSchedule}. Nothing is logged:
 * rates, amounts and names are the owner's data (hard rule 11).
 */
@Service
public class DebtService {

    /** The highest rate: 100%, in thousandths of a percent. */
    static final long MAX_RATE_THOUSANDTHS = 100_000;

    private static final Pattern RATE = Pattern.compile("([0-9]+)(?:[.,]([0-9]+))?");

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;

    public DebtService(JdbcClient jdbc, Clock clock, AccountService accounts) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
    }

    // ----- reading what the owner typed

    /**
     * Reads a yearly rate typed as a percentage with at most three decimals, {@code .} or {@code ,} as the separator ({@code 6},
     * {@code 6.5}, {@code 2,565}), into thousandths of a percent. {@code Money.parse} is not used: it would call {@code 2,565} ambiguous.
     * No sign, no more than three decimals, not above 100.
     */
    public static long parseRate(String typed) {
        String text = typed == null ? "" : typed.strip();
        if (text.isEmpty()) {
            throw new DebtException(DebtException.Reason.RATE_REQUIRED);
        }
        if (text.charAt(0) == '-' || text.charAt(0) == '+') {
            throw new DebtException(DebtException.Reason.RATE_SIGNED);
        }
        Matcher match = RATE.matcher(text);
        if (!match.matches()) {
            throw new DebtException(DebtException.Reason.RATE_INVALID);
        }
        String decimals = match.group(2) == null ? "" : match.group(2);
        if (decimals.length() > 3) {
            throw new DebtException(DebtException.Reason.RATE_DECIMALS);
        }
        String whole = match.group(1).replaceFirst("^0+(?=.)", "");
        if (whole.length() > 3) {
            throw new DebtException(DebtException.Reason.RATE_TOO_HIGH);
        }
        long thousandths = Long.parseLong(whole) * 1000 + Long.parseLong((decimals + "000").substring(0, 3));
        if (thousandths > MAX_RATE_THOUSANDTHS) {
            throw new DebtException(DebtException.Reason.RATE_TOO_HIGH);
        }
        return thousandths;
    }

    /** Reads a typed date; a blank one is no date. */
    public static LocalDate parseDate(String typed) {
        if (typed == null || typed.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(typed.strip());
        } catch (DateTimeParseException e) {
            throw new DebtException(DebtException.Reason.DATE_INVALID);
        }
    }

    // ----- reading

    /** The kind of the debt, empty until the owner chose one (with the first terms). */
    public Optional<DebtKind> kind(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("select debt_kind from debt where account_id = ?")
                .param(accountId)
                .query((rs, row) -> DebtKind.parse(rs.getString("debt_kind")))
                .optional();
    }

    /** Oldest first: the order the calculation reads them in. */
    public List<DebtTerms> terms(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("""
                        select id, account_id, applies_from, rate_thousandths, monthly_amount_cents, currency, entered_at
                        from debt_terms where account_id = ? order by applies_from, id
                        """)
                .param(accountId)
                .query(DebtService::terms)
                .list();
    }

    public DebtTerms getTerms(long accountId, long termsId) {
        return jdbc.sql("""
                        select id, account_id, applies_from, rate_thousandths, monthly_amount_cents, currency, entered_at
                        from debt_terms where id = ? and account_id = ?
                        """)
                .params(termsId, accountId)
                .query(DebtService::terms)
                .optional()
                .orElseThrow(() -> new DebtException(DebtException.Reason.NOT_FOUND));
    }

    /** Every debt: the account and its kind, in account order, for the export (issue #163). */
    public List<StoredDebt> storedDebts() {
        return jdbc.sql("select account_id, debt_kind, entered_at from debt order by account_id")
                .query((rs, row) -> new StoredDebt(rs.getLong("account_id"), DebtKind.parse(rs.getString("debt_kind")),
                        Instant.parse(rs.getString("entered_at"))))
                .list();
    }

    /**
     * Every terms row in {@code id} order, {@code limit} at a time, the ones after {@code afterId} (null: from the start); for the
     * export, which writes one batch before it reads the next.
     */
    public List<DebtTerms> termsBatch(Long afterId, int limit) {
        return jdbc.sql("""
                        select id, account_id, applies_from, rate_thousandths, monthly_amount_cents, currency, entered_at
                        from debt_terms where id > ? order by id limit ?
                        """)
                .params(afterId == null ? 0L : afterId, limit)
                .query(DebtService::terms)
                .list();
    }


    // ----- the lender and the payments linked to transactions (issue #287)

    /** The IBAN or name the payments go to, empty until the owner entered one. */
    public Optional<DebtLender> lender(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("select account_id, counterparty_name, counterparty_iban, changed_at from debt_lender where account_id = ?")
                .param(accountId)
                .query(DebtService::lender)
                .optional();
    }

    /** Every lender in account order, for the export. */
    public List<DebtLender> storedLenders() {
        return jdbc.sql("select account_id, counterparty_name, counterparty_iban, changed_at from debt_lender order by account_id")
                .query(DebtService::lender)
                .list();
    }

    /** Every confirmed payment in transaction order, for the export. */
    public List<StoredDebtLink> storedLinks() {
        return jdbc.sql("select transaction_id, account_id, linked_at from debt_link order by transaction_id")
                .query((rs, row) -> new StoredDebtLink(rs.getLong("transaction_id"), rs.getLong("account_id"), Instant.parse(rs.getString("linked_at"))))
                .list();
    }

    /** The fixed cost that stands for the monthly payment of this debt (issue #288), when the owner made or linked one. */
    public Optional<Long> fixedCostId(long accountId) {
        return jdbc.sql("select fixed_cost_id from debt_fixed_cost where account_id = ?").param(accountId).query(Long.class).optional();
    }

    /** The fixed cost of a debt as the debt's page shows it (issue #288): the link, its name and the amount it has now. */
    public record DebtFixedCost(long fixedCostId, String name, Money amount) {
    }

    /** The fixed cost linked to this debt with its name and amount, empty when there is none. */
    public Optional<DebtFixedCost> fixedCost(long accountId) {
        return jdbc.sql("""
                select f.id, f.name, f.amount_cents from debt_fixed_cost d join fixed_cost f on f.id = d.fixed_cost_id where d.account_id = ?""")
                .param(accountId).query((rs, row) -> new DebtFixedCost(rs.getLong("id"), rs.getString("name"), Money.ofCents(rs.getLong("amount_cents")))).optional();
    }

    /**
     * What the form of a new fixed cost is filled in with when it is made from a debt (issue #288): the debt's name and scope, the monthly payment
     * in force today, and the lender (the account's own IBAN when none is entered). Nothing is stored; the owner saves the form.
     *
     * @throws DebtException when the account is no debt in use, has no kind, or has no monthly payment in force
     */
    public FixedCostOffer fixedCostOffer(long accountId) {
        Account account = requireEditable(accountId);
        if (kind(accountId).isEmpty()) {
            throw new DebtException(DebtException.Reason.KIND_REQUIRED);
        }
        if (fixedCostId(accountId).isPresent()) {
            throw new DebtException(DebtException.Reason.FIXED_COST_EXISTS);
        }
        Money payment = paymentInForce(accountId).orElseThrow(() -> new DebtException(DebtException.Reason.NO_PAYMENT));
        DebtLender lender = lender(accountId).orElse(null);
        String name = lender == null ? null : lender.counterpartyName();
        String iban = lender != null && lender.counterpartyIban() != null ? lender.counterpartyIban() : lender == null ? account.iban() : null;
        return new FixedCostOffer(account, payment, name, iban);
    }

    /** See {@link #fixedCostOffer}. */
    public record FixedCostOffer(Account account, Money payment, String counterpartyName, String counterpartyIban) {
    }

    /** Every debt's fixed cost in account order, for the export. */
    public List<StoredDebtFixedCost> storedFixedCostLinks() {
        return jdbc.sql("select account_id, fixed_cost_id, linked_at from debt_fixed_cost order by account_id")
                .query((rs, row) -> new StoredDebtFixedCost(rs.getLong("account_id"), rs.getLong("fixed_cost_id"), Instant.parse(rs.getString("linked_at"))))
                .list();
    }

    /**
     * The monthly payment of the terms in force today (the newest terms that have started), for the fixed cost the page offers; empty with no
     * terms, with terms that have not started, or for a pause (a payment of zero): there is nothing to make a fixed cost of then.
     */
    public Optional<Money> paymentInForce(long accountId) {
        LocalDate today = accounts.today();
        return terms(accountId).stream().filter(t -> !t.appliesFrom().isAfter(today)).max(Comparator.comparing(DebtTerms::appliesFrom))
                .map(DebtTerms::payment).filter(payment -> payment.cents() > 0);
    }

    /** Every dismissed suggestion in account, then transaction order, for the export. */
    public List<StoredDebtRejection> storedRejections() {
        return jdbc.sql("select account_id, transaction_id, rejected_at from debt_link_rejection order by account_id, transaction_id")
                .query((rs, row) -> new StoredDebtRejection(rs.getLong("account_id"), rs.getLong("transaction_id"), Instant.parse(rs.getString("rejected_at"))))
                .list();
    }

    /** The payments the owner confirmed, newest booking first; a link whose row is no longer spending (corrected to zero or money in) is kept but not listed. */
    public List<DebtLink> links(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("""
                        select l.transaction_id, l.account_id, l.linked_at, t.booking_date, t.amount_cents, a.name as account_name
                        from debt_link l join transactions t on t.id = l.transaction_id join account a on a.id = t.account_id
                        where l.account_id = ? and t.amount_cents < 0 order by t.booking_date desc, t.id desc
                        """)
                .param(accountId)
                .query((rs, row) -> new DebtLink(rs.getLong("transaction_id"), rs.getLong("account_id"), LocalDate.parse(rs.getString("booking_date")),
                        rs.getString("account_name"), Money.ofCents(Math.negateExact(rs.getLong("amount_cents"))), Instant.parse(rs.getString("linked_at"))))
                .list();
    }

    /** The debt a transaction is linked to (issue #561): the account of the debt and its name. */
    public record DebtOf(long accountId, String accountName) {
    }

    /**
     * The debt each of these transactions is a confirmed link of (issue #561), for the page of a transaction and the transactions file: a
     * transaction without a link is not in the map, and neither is one whose row is no longer spending, because the calculation leaves it out
     * as well ({@link #links}). Reads only; one query for the whole page of ids.
     */
    public Map<Long, DebtOf> debtsOf(Collection<Long> transactionIds) {
        Map<Long, DebtOf> found = new HashMap<>();
        if (transactionIds.isEmpty()) {
            return found;
        }
        jdbc.sql("""
                        select l.transaction_id, l.account_id, a.name
                        from debt_link l join transactions t on t.id = l.transaction_id join account a on a.id = l.account_id
                        where l.transaction_id in (:ids) and t.amount_cents < 0
                        """)
                .param("ids", transactionIds)
                .query(rs -> {
                    found.put(rs.getLong("transaction_id"), new DebtOf(rs.getLong("account_id"), rs.getString("name")));
                });
        return found;
    }

    /** The confirmed payments as the calculation takes them: the booking day and what was paid, in positive cents. */
    public List<DebtSchedule.Paid> paid(long accountId) {
        return links(accountId).stream().map(l -> new DebtSchedule.Paid(l.bookingDate(), l.amount().cents())).toList();
    }

    /**
     * The booked transactions that look like a payment of this debt, newest first, worked out from what is stored when this is read
     * (a page read writes nothing). A row is suggested when all of these hold: it is booked spending on an account of the debt
     * account's scope (archived ones included, not the bookkeeping account, not the debt account itself); it is booked after the day
     * of the oldest balance entered; its counterparty is the lender (the IBAN when there is one, else the name; with no lender the debt
     * account's own IBAN); its amount is within a tenth of the monthly payment in force on its booking day (no terms, or a pause: none);
     * it is not linked to any debt and not dismissed for this one; and, once a payment is confirmed, it is booked within
     * {@link FixedCostService#MATCH_DAYS} days of a whole number of months from the newest confirmed one. None for an archived account.
     */
    public List<DebtProposal> proposals(long accountId) {
        Account account = accounts.get(accountId);
        if (account.kind() != Kind.DEBT || account.archived() || account.source() == Source.BOOKKEEPING) {
            return List.of();
        }
        List<BalanceEntry> days = accounts.dailyHistory(accountId);
        List<DebtSchedule.Terms> terms = terms(accountId).stream()
                .map(t -> new DebtSchedule.Terms(t.appliesFrom(), t.rateThousandths(), t.payment().cents())).toList();
        Optional<DebtLender> lender = lender(accountId);
        String wantedIban = lender.map(DebtLender::counterpartyIban).orElse(null);
        String wantedName = lender.map(l -> TransactionService.normalise(l.counterpartyName())).orElse("");
        if (lender.isEmpty() && account.iban() != null) {
            wantedIban = FixedCostService.compactIban(account.iban());
        }
        if (days.isEmpty() || terms.isEmpty() || wantedIban == null && wantedName.isEmpty()) {
            return List.of();
        }
        LocalDate anchor = jdbc.sql("select max(t.booking_date) from debt_link l join transactions t on t.id = l.transaction_id where l.account_id = ?")
                .param(accountId)
                .query(String.class)
                .optional()
                .map(LocalDate::parse)
                .orElse(null);
        String iban = wantedIban;
        String name = wantedName;
        List<DebtProposal> found = new ArrayList<>();
        jdbc.sql("""
                        select t.id, t.booking_date, t.amount_cents, a.name as account_name, t.counterparty_name, t.counterparty_iban,
                               t.clean_counterparty, t.clean_counterparty_iban, t.clean_version
                        from transactions t join account a on a.id = t.account_id
                        where a.scope = ? and a.source <> 'bookkeeping' and a.id <> ? and t.status = 'booked' and t.amount_cents < 0
                          and t.booking_date > ?
                          and t.id not in (select transaction_id from debt_link)
                          and t.id not in (select transaction_id from debt_link_rejection where account_id = ?)
                        order by t.booking_date desc, t.id desc
                        """)
                .params(account.scope().code(), accountId, days.getFirst().date().toString(), accountId)
                .query((rs, row) -> {
                    long cents = rs.getLong("amount_cents");
                    LocalDate booked = LocalDate.parse(rs.getString("booking_date"));
                    if (cents != Long.MIN_VALUE && FixedCostService.isCounterparty(iban, name, rs) && fits(-cents, booked, terms, anchor)) {
                        found.add(new DebtProposal(rs.getLong("id"), booked, rs.getString("account_name"), Money.ofCents(-cents)));
                    }
                    return null;
                })
                .list();
        return found;
    }

    /** The amount rule (within a tenth of the monthly payment in force that day) and the date rule (a whole number of months from the newest link). */
    private static boolean fits(long paidCents, LocalDate booked, List<DebtSchedule.Terms> terms, LocalDate anchor) {
        long expected = DebtSchedule.termsOn(terms, booked).map(DebtSchedule.Terms::paymentCents).orElse(0L);
        if (expected <= 0 || !ReservationService.amountClose(ReservationService.amountGap(paidCents, expected), expected)) {
            return false;
        }
        if (anchor == null) {
            return true;
        }
        long months = ChronoUnit.MONTHS.between(YearMonth.from(anchor), YearMonth.from(booked));
        for (long k = months - 1; k <= months + 1; k++) {
            if (Math.abs(ChronoUnit.DAYS.between(booked, anchor.plusMonths(k))) <= FixedCostService.MATCH_DAYS) {
                return true;
            }
        }
        return false;
    }

    // ----- writing

    /**
     * Chooses the kind of a debt. Refused for a general loan while a pause (a payment of zero) is entered: a general loan has a fixed
     * payment.
     */
    @Transactional
    public void setKind(long accountId, DebtKind kind) {
        requireEditable(accountId);
        if (kind == null) {
            throw new DebtException(DebtException.Reason.KIND_REQUIRED);
        }
        if (kind == DebtKind.GENERAL && hasPause(accountId)) {
            throw new DebtException(DebtException.Reason.KIND_HAS_PAUSE);
        }
        storeKind(accountId, kind);
    }

    /**
     * Adds the terms from a day on. The first terms of a debt choose its kind ({@code kindIfNew}, required then); after that the kind
     * is the stored one and {@code kindIfNew} is ignored. A future day is accepted (a rate the lender announced).
     */
    @Transactional
    public DebtTerms addTerms(long accountId, DebtKind kindIfNew, LocalDate appliesFrom, long rateThousandths, Money payment) {
        requireEditable(accountId);
        DebtKind kind = kind(accountId).orElse(null);
        if (kind == null) {
            if (kindIfNew == null) {
                throw new DebtException(DebtException.Reason.KIND_REQUIRED);
            }
            kind = kindIfNew;
        }
        check(kind, appliesFrom, rateThousandths, payment);
        requireDayFree(accountId, appliesFrom, null);
        if (kind(accountId).isEmpty()) {
            storeKind(accountId, kind);
        }
        KeyHolder key = new GeneratedKeyHolder();
        try {
            jdbc.sql("insert into debt_terms (account_id, applies_from, rate_thousandths, monthly_amount_cents, currency, entered_at) values (?, ?, ?, ?, ?, ?)")
                    .params(accountId, appliesFrom.toString(), rateThousandths, payment.cents(), Regional.currency(), Instant.now(clock).toString())
                    .update(key);
        } catch (DataIntegrityViolationException e) { // two submits of the same day at once: the unique index decides
            throw new DebtException(DebtException.Reason.DATE_TAKEN);
        }
        return getTerms(accountId, key.getKey().longValue());
    }

    @Transactional
    public DebtTerms correctTerms(long accountId, long termsId, LocalDate appliesFrom, long rateThousandths, Money payment) {
        requireEditable(accountId);
        getTerms(accountId, termsId);
        check(kind(accountId).orElseThrow(() -> new DebtException(DebtException.Reason.KIND_REQUIRED)), appliesFrom, rateThousandths, payment);
        requireDayFree(accountId, appliesFrom, termsId);
        try {
            jdbc.sql("update debt_terms set applies_from = ?, rate_thousandths = ?, monthly_amount_cents = ? where id = ? and account_id = ?")
                    .params(appliesFrom.toString(), rateThousandths, payment.cents(), termsId, accountId)
                    .update();
        } catch (DataIntegrityViolationException e) {
            throw new DebtException(DebtException.Reason.DATE_TAKEN);
        }
        return getTerms(accountId, termsId);
    }

    @Transactional
    public void removeTerms(long accountId, long termsId) {
        requireEditable(accountId);
        getTerms(accountId, termsId);
        jdbc.sql("delete from debt_terms where id = ? and account_id = ?").params(termsId, accountId).update();
    }


    /**
     * Sets the lender: the IBAN or name the payments go to. Both empty removes it. Needs a kind of debt. Links and dismissals are never
     * touched: a changed lender only changes what is suggested from now on.
     */
    @Transactional
    public void setLender(long accountId, String name, String iban) {
        requireEditable(accountId);
        String cleanName = name == null || name.isBlank() ? null : name.strip();
        if (cleanName != null && cleanName.length() > AccountService.MAX_NAME_LENGTH) {
            throw new DebtException(DebtException.Reason.LENDER_TOO_LONG);
        }
        String cleanIban;
        try {
            cleanIban = AccountService.cleanIban(iban);
        } catch (AccountException e) {
            throw new DebtException(DebtException.Reason.LENDER_IBAN_INVALID);
        }
        if (cleanName == null && cleanIban == null) {
            jdbc.sql("delete from debt_lender where account_id = ?").param(accountId).update();
            return;
        }
        if (kind(accountId).isEmpty()) {
            throw new DebtException(DebtException.Reason.KIND_REQUIRED);
        }
        jdbc.sql("""
                        insert into debt_lender (account_id, counterparty_name, counterparty_iban, changed_at) values (?, ?, ?, ?)
                        on conflict (account_id) do update set counterparty_name = excluded.counterparty_name,
                            counterparty_iban = excluded.counterparty_iban, changed_at = excluded.changed_at
                        """)
                .params(accountId, cleanName, cleanIban, Instant.now(clock).toString())
                .update();
    }

    /**
     * Says that this fixed cost is the monthly payment of the debt (issue #288), so the debt's page links to it. Replaces the debt's earlier
     * fixed cost. The debt must be in use and have a kind; a fixed cost stands for one debt only (the primary key and the unique column).
     */
    @Transactional
    public void linkFixedCost(long accountId, long fixedCostId) {
        requireEditable(accountId);
        if (kind(accountId).isEmpty()) {
            throw new DebtException(DebtException.Reason.KIND_REQUIRED);
        }
        jdbc.sql("""
                        insert into debt_fixed_cost (account_id, fixed_cost_id, linked_at) values (?, ?, ?)
                        on conflict (account_id) do update set fixed_cost_id = excluded.fixed_cost_id, linked_at = excluded.linked_at
                        """)
                .params(accountId, fixedCostId, Instant.now(clock).toString())
                .update();
    }

    /**
     * Makes the debt's fixed cost and links it in one transaction (issue #597): {@code create} runs first and its result is linked, so a link that
     * is refused or fails takes the new fixed cost with it and none is left without its link.
     */
    @Transactional
    public FixedCost createFixedCostAndLink(long accountId, Supplier<FixedCost> create) {
        FixedCost created = create.get();
        linkFixedCost(accountId, created.id());
        return created;
    }

    /** Confirms a suggestion: the payment counts from now on. The rule is checked again here, so a row that no longer fits is refused. */
    @Transactional
    public void link(long accountId, long transactionId) {
        requireEditable(accountId);
        requireTransaction(transactionId);
        requireProposed(accountId, transactionId);
        try {
            jdbc.sql("insert into debt_link (transaction_id, account_id, linked_at) values (?, ?, ?)")
                    .params(transactionId, accountId, Instant.now(clock).toString())
                    .update();
        } catch (DataIntegrityViolationException e) { // two confirmations at once: the primary key decides
            throw new DebtException(DebtException.Reason.LINK_TAKEN);
        }
    }

    /** Removes a confirmed payment and nothing else: the row may be suggested again. */
    @Transactional
    public void unlink(long accountId, long transactionId) {
        requireEditable(accountId);
        int removed = jdbc.sql("delete from debt_link where transaction_id = ? and account_id = ?").params(transactionId, accountId).update();
        if (removed == 0) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
    }

    /** Dismisses a suggestion for this debt: it is not suggested again for it. Dismissing twice stores one row. */
    @Transactional
    public void reject(long accountId, long transactionId) {
        requireEditable(accountId);
        requireTransaction(transactionId);
        boolean already = jdbc.sql("select count(*) from debt_link_rejection where account_id = ? and transaction_id = ?")
                .params(accountId, transactionId).query(Integer.class).single() > 0;
        if (already) {
            return; // dismissing twice is the same answer
        }
        requireProposed(accountId, transactionId);
        jdbc.sql("insert or ignore into debt_link_rejection (account_id, transaction_id, rejected_at) values (?, ?, ?)")
                .params(accountId, transactionId, Instant.now(clock).toString())
                .update();
    }

    /**
     * The suggestions the owner dismissed for this debt, newest booking first: what "Not this debt" hid, so it can be asked about again. A
     * dismissed row that is no longer booked spending is kept but not listed (as with {@link #links}).
     */
    public List<DebtProposal> dismissed(long accountId) {
        accounts.get(accountId);
        return jdbc.sql("""
                        select t.id, t.booking_date, t.amount_cents, a.name as account_name
                        from debt_link_rejection r join transactions t on t.id = r.transaction_id join account a on a.id = t.account_id
                        where r.account_id = ? and t.status = 'booked' and t.amount_cents < 0 order by t.booking_date desc, t.id desc
                        """)
                .param(accountId)
                .query((rs, row) -> new DebtProposal(rs.getLong("id"), LocalDate.parse(rs.getString("booking_date")), rs.getString("account_name"),
                        Money.ofCents(Math.negateExact(rs.getLong("amount_cents")))))
                .list();
    }

    /** Takes a dismissal back: the row is suggested again when it still fits. Nothing else changes; a row that was not dismissed is not found. */
    @Transactional
    public void askAgain(long accountId, long transactionId) {
        requireEditable(accountId);
        int removed = jdbc.sql("delete from debt_link_rejection where account_id = ? and transaction_id = ?").params(accountId, transactionId).update();
        if (removed == 0) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
    }

    private void requireTransaction(long transactionId) {
        boolean exists = jdbc.sql("select count(*) from transactions where id = ?").param(transactionId).query(Integer.class).single() > 0;
        if (!exists) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
    }

    private void requireProposed(long accountId, long transactionId) {
        if (proposals(accountId).stream().noneMatch(p -> p.transactionId() == transactionId)) {
            throw new DebtException(DebtException.Reason.PROPOSAL_GONE);
        }
    }

    // ----- rules

    /** An account of kind debt, of any source (the terms are the owner's own record), that is not archived and not the bookkeeping account. */
    private Account requireEditable(long accountId) {
        Account account;
        try {
            account = accounts.get(accountId);
        } catch (AccountException e) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
        if (account.source() == Source.BOOKKEEPING) {
            throw new DebtException(DebtException.Reason.BOOKKEEPING);
        }
        if (account.kind() != Kind.DEBT) {
            throw new DebtException(DebtException.Reason.NOT_DEBT);
        }
        if (account.archived()) {
            throw new DebtException(DebtException.Reason.ARCHIVED);
        }
        return account;
    }

    private static void check(DebtKind kind, LocalDate appliesFrom, long rateThousandths, Money payment) {
        if (appliesFrom == null) {
            throw new DebtException(DebtException.Reason.DATE_REQUIRED);
        }
        if (rateThousandths < 0 || rateThousandths > MAX_RATE_THOUSANDTHS) {
            throw new DebtException(DebtException.Reason.RATE_TOO_HIGH);
        }
        if (payment.isNegative()) {
            throw new DebtException(DebtException.Reason.PAYMENT_NEGATIVE);
        }
        if (payment.isZero() && kind == DebtKind.GENERAL) {
            throw new DebtException(DebtException.Reason.PAUSE_NOT_GENERAL);
        }
    }

    /** One terms row per day: {@code replacing} is the row that the new values take the place of. */
    private void requireDayFree(long accountId, LocalDate appliesFrom, Long replacing) {
        boolean taken = jdbc.sql("select count(*) from debt_terms where account_id = ? and applies_from = ? and id <> ?")
                .params(accountId, appliesFrom.toString(), replacing == null ? 0L : replacing)
                .query(Integer.class)
                .single() > 0;
        if (taken) {
            throw new DebtException(DebtException.Reason.DATE_TAKEN);
        }
    }

    private boolean hasPause(long accountId) {
        return jdbc.sql("select count(*) from debt_terms where account_id = ? and monthly_amount_cents = 0")
                .param(accountId)
                .query(Integer.class)
                .single() > 0;
    }

    private void storeKind(long accountId, DebtKind kind) {
        try {
            jdbc.sql("""
                            insert into debt (account_id, debt_kind, entered_at) values (?, ?, ?)
                            on conflict (account_id) do update set debt_kind = excluded.debt_kind
                            """)
                    .params(accountId, kind.code(), Instant.now(clock).toString())
                    .update();
        } catch (DataIntegrityViolationException e) {
            throw new DebtException(DebtException.Reason.NOT_FOUND);
        }
    }

    private static DebtLender lender(ResultSet rs, int row) throws SQLException {
        return new DebtLender(rs.getLong("account_id"), rs.getString("counterparty_name"), rs.getString("counterparty_iban"),
                Instant.parse(rs.getString("changed_at")));
    }

    private static DebtTerms terms(ResultSet rs, int row) throws SQLException {
        return new DebtTerms(
                rs.getLong("id"),
                rs.getLong("account_id"),
                LocalDate.parse(rs.getString("applies_from")),
                rs.getLong("rate_thousandths"),
                Money.of(rs.getLong("monthly_amount_cents"), rs.getString("currency")),
                Instant.parse(rs.getString("entered_at")));
    }
}
