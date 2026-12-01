package finances.accounts;

import finances.money.Money;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Optional;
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
 * row (hard rule 10). What the terms mean for the balance is worked out in {@code finances.money.DebtSchedule}. Nothing is logged:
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
                    .params(accountId, appliesFrom.toString(), rateThousandths, payment.cents(), Money.EUR, Instant.now(clock).toString())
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
