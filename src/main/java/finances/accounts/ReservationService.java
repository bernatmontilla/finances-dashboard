package finances.accounts;

import finances.accounts.ReservationException.Reason;
import finances.money.Money;
import finances.money.Regional;
import finances.money.Reserving;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reservations (issue #20): virtual pots for an upcoming expense. No money moves. This is the only code that writes the
 * {@code reservation} table, and no sync, import or restore path touches it (hard rule 10); the rule for what is reserved so far
 * is {@link Reserving}, and "today" is the application's own calendar day, as everywhere. Nothing here logs: names and amounts are
 * the owner's data (hard rule 11).
 *
 * <p>What is reserved so far is never stored: a reservation keeps an anchor (a day and the amount reserved on it) and the rest is
 * worked out. Changing the amount or the due date of a running reservation, and setting what is reserved by hand, move the anchor
 * to today: what was reserved stays reserved (at most the new amount) and the rest is spread over the time left.
 */
@Service
public class ReservationService {

    private static final String COLUMNS = """
            id, name, scope, amount_cents, currency, due_date, yearly, anchor_date, anchor_cents, follows_id,
            created_at, changed_at, closed_at, transaction_id""";

    /** How far before the earlier of today and the due date the payments offered for closing start. */
    static final int CANDIDATE_DAYS_BEFORE = 60;
    /** The most payments offered for closing. */
    static final int MAX_CANDIDATES = 100;
    /** A payment is likely when it is within this many days of the due date... */
    static final int LIKELY_DAYS = 14;
    /** ...and its amount is within one tenth of the reserved amount. */
    private static final long LIKELY_AMOUNT_DIVISOR = 10;

    private final JdbcClient jdbc;
    private final Clock clock;
    private final AccountService accounts;
    private final TransactionService transactions;

    public ReservationService(JdbcClient jdbc, Clock clock, AccountService accounts, TransactionService transactions) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.accounts = accounts;
        this.transactions = transactions;
    }

    // ----- reading

    public Optional<Reservation> find(long id) {
        return jdbc.sql("select " + COLUMNS + " from reservation where id = ?").param(id).query(ReservationService::map).optional();
    }

    public Reservation get(long id) {
        return find(id).orElseThrow(() -> new ReservationException(Reason.NOT_FOUND));
    }

    /** Every reservation, open and closed, in {@code id} order (the CSV export, issue #163). */
    public List<Reservation> all() {
        return jdbc.sql("select " + COLUMNS + " from reservation order by id").query(ReservationService::map).list();
    }

    /** The open reservations of a scope, the earliest due date first. */
    public List<Reservation> open(Scope scope) {
        return jdbc.sql("select " + COLUMNS + " from reservation where scope = ? and closed_at is null order by due_date, id")
                .param(scope.code()).query(ReservationService::map).list();
    }

    /** The closed reservations of a scope, the one closed last first. */
    public List<Reservation> closed(Scope scope) {
        return jdbc.sql("select " + COLUMNS + " from reservation where scope = ? and closed_at is not null order by closed_at desc, id desc")
                .param(scope.code()).query(ReservationService::map).list();
    }

    /** The reservations closed against this transaction (issue #84), for its page. Read only. */
    public List<Reservation> closedAgainst(long transactionId) {
        return jdbc.sql("select " + COLUMNS + " from reservation where transaction_id = ? order by closed_at desc, id desc")
                .param(transactionId).query(ReservationService::map).list();
    }

    /** Is another closed reservation (not {@code reservationId}) closed against this payment? A reopened one has no link left. */
    public boolean closesAnother(long reservationId, long transactionId) {
        return jdbc.sql("select count(*) from reservation where transaction_id = ? and id <> ? and closed_at is not null")
                .params(transactionId, reservationId).query(Long.class).single() > 0;
    }

    /** The closed reservations of a scope with the payment each was closed against, in the order of {@link #closed}. */
    public List<ClosedReservation> closedWithPayments(Scope scope) {
        List<ClosedReservation> result = new ArrayList<>();
        for (Reservation reservation : closed(scope)) {
            if (reservation.transactionId() == null) {
                result.add(new ClosedReservation(reservation, null, null, null));
                continue;
            }
            Transaction payment = transactions.get(reservation.transactionId());
            if (payment.amount().cents() >= 0) { // the bank later turned the row into money received: it no longer is a payment
                result.add(new ClosedReservation(reservation, null, null, null));
                continue;
            }
            Money paid = payment.amount().negate();
            result.add(new ClosedReservation(reservation, payment, paid, paid.minus(reservation.amount())));
        }
        return result;
    }

    /**
     * What happened to the reservations of a scope in a past month (issue #243), for the monthly review. Open at the end of the month: created by
     * then and not closed by then, each with what it built up in the month where {@link Reserving#buildIn} can tell (the earliest due date first).
     * Closed in the month: the closed reservations whose closing day, in the application's calendar, is in it, with the payment each was closed against
     * and the difference to what was reserved (the one {@link #closedWithPayments} says), the one closed last first. Reads only, stores nothing.
     */
    public ReservationReview reviewOf(Scope scope, YearMonth month) {
        LocalDate last = month.atEndOfMonth();
        List<ReservationReview.Line> openAtEnd = new ArrayList<>();
        for (Reservation r : all()) {
            if (r.scope() != scope || day(r.createdAt()).isAfter(last) || (r.closedAt() != null && !day(r.closedAt()).isAfter(last))) {
                continue;
            }
            var build = Reserving.buildIn(r.amount(), r.dueDate(), r.anchorDate(), r.anchorAmount(), day(r.createdAt()), month);
            openAtEnd.add(build.map(b -> new ReservationReview.Line(r, true, b.atStart(), b.atEnd(), b.builtUp(), last.isAfter(r.dueDate())))
                    .orElseGet(() -> new ReservationReview.Line(r, false, null, null, null, last.isAfter(r.dueDate()))));
        }
        openAtEnd.sort(Comparator.comparing((ReservationReview.Line line) -> line.reservation().dueDate()).thenComparingLong(line -> line.reservation().id()));
        List<ClosedReservation> closed = closedWithPayments(scope).stream()
                .filter(each -> YearMonth.from(day(each.reservation().closedAt())).equals(month)).toList();
        return new ReservationReview(month, openAtEnd, closed);
    }

    private LocalDate day(Instant at) {
        return at.atZone(accounts.zone()).toLocalDate();
    }

    /**
     * The recent booked payments of the reservation's scope that it can be closed against, a private expense of the bookkeeping tool
     * among them (issue #173): booked spending from 60 days before the
     * earlier of today and the due date up to today, at most 100. The likely ones come first: an amount within one tenth of the
     * reserved amount and a date within 14 days of the due date, the closest amount first, then the closest date, then the earliest
     * stored. The rest follow, newest first.
     */
    public List<PaymentCandidate> paymentCandidates(long id) {
        return paymentCandidates(get(id));
    }

    private List<PaymentCandidate> paymentCandidates(Reservation reservation) {
        long id = reservation.id();
        LocalDate today = accounts.today();
        LocalDate earliest = reservation.dueDate().isBefore(today) ? reservation.dueDate() : today;
        List<Transaction> recent = transactions.bookedSpending(reservation.scope(), earliest.minusDays(CANDIDATE_DAYS_BEFORE), today,
                MAX_CANDIDATES, true);
        Set<Long> taken = takenPayments(id);
        List<PaymentCandidate> likely = new ArrayList<>();
        List<PaymentCandidate> others = new ArrayList<>();
        for (Transaction transaction : recent) {
            boolean close = isLikely(reservation, transaction);
            (close ? likely : others).add(new PaymentCandidate(transaction, close, taken.contains(transaction.id())));
        }
        likely.sort(Comparator
                .comparingLong((PaymentCandidate c) -> amountGap(reservation, c.transaction()))
                .thenComparingLong(c -> Math.abs(ChronoUnit.DAYS.between(c.transaction().bookingDate(), reservation.dueDate())))
                .thenComparingLong(c -> c.transaction().id()));
        List<PaymentCandidate> all = new ArrayList<>(likely);
        all.addAll(others);
        return all;
    }

    /**
     * The payment proposed for closing an open reservation (issue #55): the first of its {@link #paymentCandidates} that is likely (the
     * one rule of issue #51, never a second matcher) and does not already close another reservation, so the closest amount, then the
     * closest date, then the earliest stored. Empty for a closed or unknown reservation and when nothing fits. Worked out when asked and
     * never stored; reads only, one query of at most {@value #MAX_CANDIDATES} rows.
     */
    public Optional<Transaction> proposedTransaction(long id) {
        return find(id).flatMap(this::proposedFor);
    }

    /** The proposal of each open reservation of a scope that has one, by reservation id. Reads only. */
    public Map<Long, Transaction> proposals(Scope scope) {
        Map<Long, Transaction> proposed = new LinkedHashMap<>();
        for (Reservation reservation : open(scope)) {
            proposedFor(reservation).ifPresent(transaction -> proposed.put(reservation.id(), transaction));
        }
        return proposed;
    }

    private Optional<Transaction> proposedFor(Reservation reservation) {
        if (!reservation.isOpen()) {
            return Optional.empty();
        }
        return paymentCandidates(reservation).stream().filter(c -> c.likely() && !c.alreadyCloses()).findFirst()
                .map(PaymentCandidate::transaction);
    }

    /**
     * Searches all the booked spending of the reservation's scope up to today for a payment to close it against (issue #54), newest first,
     * {@link TransactionService#PAGE_SIZE} to a page. {@code text} is searched as on the transactions page, {@code from} and {@code to}
     * bound the booking day; a blank {@code to}, or one after today, means today. Each row is marked as in {@link #paymentCandidates}, but
     * the order stays newest first. Throws {@link ReservationException.Reason#NOT_FOUND} for an unknown reservation.
     */
    public PaymentCandidatePage searchPayments(long id, String text, LocalDate from, LocalDate to, int page) {
        Reservation reservation = get(id);
        LocalDate today = accounts.today();
        LocalDate end = to == null || to.isAfter(today) ? today : to;
        TransactionPage found = transactions.bookedSpending(reservation.scope(),
                new TransactionFilter(text, null, null, from, end, null, null, null), page, true);
        Set<Long> taken = takenPayments(id);
        List<PaymentCandidate> items = found.items().stream()
                .map(transaction -> new PaymentCandidate(transaction, isLikely(reservation, transaction), taken.contains(transaction.id())))
                .toList();
        return new PaymentCandidatePage(items, found.page(), found.hasNext());
    }

    /**
     * The transactions that a closed reservation is closed against: money set aside beforehand for one bill. The forecast leaves them out of the
     * average of everyday spending, because a bill that comes back is an open reservation and leaves the forecast as an event of its own.
     */
    public Set<Long> linkedPayments() {
        return new HashSet<>(jdbc.sql("select distinct transaction_id from reservation where transaction_id is not null and closed_at is not null")
                .query(Long.class).list());
    }

    /** The payments that another closed reservation is closed against (issue #60). */
    private Set<Long> takenPayments(long id) {
        return new HashSet<>(jdbc.sql("select distinct transaction_id from reservation where transaction_id is not null "
                + "and closed_at is not null and id <> ?").param(id).query(Long.class).list());
    }

    /** How far a payment is from the reserved amount in cents; the largest value when that does not fit (it is then never close). */
    private static long amountGap(Reservation reservation, Transaction transaction) {
        try {
            return amountGap(transaction.amount().negate().cents(), reservation.amount().cents());
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /** The distance between two amounts in cents; the largest value when it does not fit (it is then never close). */
    static long amountGap(long paidCents, long expectedCents) {
        try {
            return Math.abs(Math.subtractExact(paidCents, expectedCents));
        } catch (ArithmeticException e) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * Whether a gap is within one tenth of the expected amount, in whole cents (10 * gap <= amount, as gap <= amount / 10 rounded
     * down). One rule for a reservation's payment and for a fixed cost's (issue #63).
     */
    static boolean amountClose(long gapCents, long expectedCents) {
        return gapCents <= expectedCents / LIKELY_AMOUNT_DIVISOR;
    }

    private static boolean isLikely(Reservation reservation, Transaction transaction) {
        long gap = amountGap(reservation, transaction);
        boolean amountClose = amountClose(gap, reservation.amount().cents());
        boolean dateClose = Math.abs(ChronoUnit.DAYS.between(transaction.bookingDate(), reservation.dueDate())) <= LIKELY_DAYS;
        return amountClose && dateClose;
    }

    /** What an open reservation stands at today. */
    public ReservationStanding standing(Reservation reservation) {
        return standing(reservation, accounts.today());
    }

    private static ReservationStanding standing(Reservation r, LocalDate today) {
        Money reserved = Reserving.reservedOn(r.amount(), r.dueDate(), r.anchorDate(), r.anchorAmount(), today);
        return new ReservationStanding(r, reserved, Reserving.perMonth(r.amount(), r.dueDate(), r.anchorDate(), r.anchorAmount(), today),
                Reserving.overdue(r.dueDate(), today));
    }

    /** The open reservations of a scope as they stand today, in the order of {@link #open}. */
    public List<ReservationStanding> openStandings(Scope scope) {
        LocalDate today = accounts.today();
        return open(scope).stream().map(r -> standing(r, today)).toList();
    }

    /** How many are open, the total reserved so far, and the first {@code limit} that come due (overdue ones first). */
    public ReservationSummary summary(Scope scope, int limit) {
        List<ReservationStanding> standings = openStandings(scope);
        List<Money> amounts = new ArrayList<>();
        for (ReservationStanding standing : standings) {
            amounts.add(standing.reserved());
        }
        return new ReservationSummary(scope, standings.size(), Money.sum(amounts), standings.stream().limit(limit).toList());
    }

    // ----- writing

    /** A new reservation: the build-up starts today at {@code alreadyReserved} (null for nothing). */
    @Transactional
    public Reservation create(String name, Scope scope, Money amount, LocalDate dueDate, boolean yearly, Money alreadyReserved) {
        String cleanName = cleanName(name);
        requireScope(scope);
        checkAmount(amount);
        LocalDate today = accounts.today();
        checkDueDate(dueDate, today);
        Money start = alreadyReserved == null ? Money.zero() : alreadyReserved;
        checkReserved(start, amount);
        return insert(cleanName, scope, amount, dueDate, yearly, today, start, null);
    }

    /**
     * Changes a reservation. A new amount or due date re-anchors it today at what is reserved now (at most the new amount);
     * changing only the name, the scope or the yearly flag keeps the anchor. A closed reservation is not edited.
     */
    @Transactional
    public Reservation update(long id, String name, Scope scope, Money amount, LocalDate dueDate, boolean yearly) {
        Reservation current = get(id);
        requireOpen(current);
        String cleanName = cleanName(name);
        requireScope(scope);
        checkAmount(amount);
        if (dueDate == null) {
            throw new ReservationException(Reason.DUE_DATE_REQUIRED);
        }
        LocalDate today = accounts.today();
        boolean moved = !amount.equals(current.amount()) || !dueDate.equals(current.dueDate());
        if (!dueDate.equals(current.dueDate())) {
            checkDueDate(dueDate, today);
        }
        LocalDate anchorDate = current.anchorDate();
        Money anchorAmount = current.anchorAmount();
        if (moved) {
            Money reservedNow = standing(current, today).reserved();
            anchorDate = today;
            anchorAmount = reservedNow.cents() < amount.cents() ? reservedNow : amount;
        }
        jdbc.sql("""
                update reservation set name = ?, scope = ?, amount_cents = ?, due_date = ?, yearly = ?, anchor_date = ?,
                    anchor_cents = ?, changed_at = ? where id = ?""")
                .params(cleanName, scope.code(), amount.cents(), dueDate.toString(), yearly ? 1 : 0, anchorDate.toString(),
                        anchorAmount.cents(), now(), id)
                .update();
        return get(id);
    }

    /**
     * Sets what is reserved so far by hand (money that is already there): the build-up continues from it, from today. Refused from
     * the due date on: the full amount counts as reserved then, so the figure would change nothing.
     */
    @Transactional
    public Reservation setReserved(long id, Money reserved) {
        Reservation current = get(id);
        requireOpen(current);
        LocalDate today = accounts.today();
        if (!today.isBefore(current.dueDate())) {
            throw new ReservationException(Reason.DUE_NOT_SETTABLE);
        }
        checkReserved(reserved, current.amount());
        jdbc.sql("update reservation set anchor_date = ?, anchor_cents = ?, changed_at = ? where id = ?")
                .params(today.toString(), reserved.cents(), now(), id).update();
        return get(id);
    }

    /**
     * Closes a reservation: it reduces nothing any more and stays listed for history. Closing a yearly one starts next year's
     * round in the same transaction: the same name, amount, scope and flag, due a year later, reserved from nothing.
     */
    @Transactional
    public Reservation close(long id) {
        return close(id, null);
    }

    /**
     * Closes a reservation against the payment that settled it (issue #51), or without one when {@code transactionId} is null. The
     * payment must exist, be booked (a bank sync may remove a pending row, which would break the link), be spending, still be reported
     * by its source (a private expense the bookkeeping tool removed is refused, issue #173), and belong to an account of the
     * reservation's scope, the bookkeeping tool's private expenses included; archived accounts count. The difference is only shown unless
     * asked for next year's round. Several
     * reservations may be closed against one payment.
     */
    @Transactional
    public Reservation close(long id, Long transactionId) {
        return close(id, transactionId, false);
    }

    /**
     * As {@link #close(long, Long)}. With {@code usePaidForNextRound}, a yearly reservation closed against a payment starts next
     * year's round at the amount paid instead of the closed round's amount (issue #60). The round is made like any other: it is not
     * a change by the owner, so reopening the closed reservation still removes it. Without a payment or without a next round the
     * flag does nothing. A paid amount over the largest reservable amount is refused and nothing changes.
     */
    @Transactional
    public Reservation close(long id, Long transactionId, boolean usePaidForNextRound) {
        Reservation current = get(id);
        requireOpen(current, Reason.ALREADY_CLOSED);
        Money nextAmount = current.amount();
        if (transactionId != null) {
            checkPayment(current, transactionId);
            if (usePaidForNextRound && current.yearly()) {
                nextAmount = transactions.get(transactionId).amount().negate();
                if (nextAmount.cents() > Reserving.MAX_AMOUNT_CENTS) {
                    throw new ReservationException(Reason.PAID_TOO_LARGE);
                }
            }
        }
        jdbc.sql("update reservation set closed_at = ?, transaction_id = ? where id = ?").params(now(), transactionId, id).update();
        if (current.yearly()) {
            insert(current.name(), current.scope(), nextAmount, aYearLater(current), true, accounts.today(),
                    Money.zero(), id);
        }
        return get(id);
    }

    /**
     * The due date of the round after this one. A date of 29 February falls on the 28th in other years; the rounds before this one tell
     * whether that is what happened, and then a leap year has the 29th again. A round the owner put on the 28th stays there: in a leap year
     * that is one on the 28th that was changed.
     */
    private LocalDate aYearLater(Reservation current) {
        LocalDate next = current.dueDate().plusYears(1);
        if (!next.isLeapYear() || next.getMonthValue() != 2 || next.getDayOfMonth() != 28) {
            return next;
        }
        Reservation round = current;
        while (round.followsId() != null) {
            Reservation before = get(round.followsId());
            boolean putThere = round.dueDate().isLeapYear() && !round.isUntouched();
            if (putThere || !before.dueDate().plusYears(1).equals(round.dueDate())) {
                return next;
            }
            if (before.dueDate().getDayOfMonth() == 29) {
                return next.withDayOfMonth(29);
            }
            round = before;
        }
        return next;
    }

    /**
     * Opens a closed reservation again. The next round that closing it started is removed if the owner never touched it; if it was
     * edited or closed the reopening is refused and nothing changes: two open rounds would reserve twice.
     */
    @Transactional
    public Reservation reopen(long id) {
        Reservation current = get(id);
        if (current.isOpen()) {
            throw new ReservationException(Reason.NOT_CLOSED);
        }
        List<Reservation> rounds = jdbc.sql("select " + COLUMNS + " from reservation where follows_id = ?").param(id)
                .query(ReservationService::map).list();
        for (Reservation next : rounds) {
            if (!next.isOpen() || !next.isUntouched()) {
                throw new ReservationException(Reason.NEXT_ROUND_CHANGED);
            }
        }
        for (Reservation next : rounds) {
            jdbc.sql("delete from reservation where id = ?").param(next.id()).update();
        }
        jdbc.sql("update reservation set closed_at = null, transaction_id = null where id = ?").param(id).update();
        return get(id);
    }

    /**
     * Moves the link of a closed reservation to another payment, or removes it when {@code transactionId} is null (issue #53), without
     * reopening it. The payment is checked as when closing ({@link #close(long, Long)}). Only the link is written: the closing time,
     * the amount, the due date, the anchor and the next round of a yearly reservation (which is never read) stay as they are. The same
     * payment again, or removing a link that is not there, changes nothing. Refused: {@link Reason#NOT_FOUND}, {@link Reason#NOT_CLOSED}
     * (an open reservation is closed against a payment instead), and what {@code checkPayment} refuses.
     */
    @Transactional
    public Reservation changePayment(long id, Long transactionId) {
        Reservation current = get(id);
        if (current.isOpen()) {
            throw new ReservationException(Reason.NOT_CLOSED);
        }
        if (transactionId != null) {
            checkPayment(current, transactionId);
        }
        jdbc.sql("update reservation set transaction_id = ? where id = ?").params(transactionId, id).update();
        return get(id);
    }

    /**
     * The owner removes an open reservation. A closed one is reopened first (history, and its link to a payment, are never one tap
     * from gone), whoever calls this. A round that followed it stays, unlinked.
     */
    @Transactional
    public void remove(long id) {
        requireOpen(get(id));
        jdbc.sql("delete from reservation where id = ?").param(id).update();
    }

    // ----- helpers

    private void checkPayment(Reservation reservation, long transactionId) {
        Transaction payment;
        try {
            payment = transactions.get(transactionId);
        } catch (TransactionException e) {
            throw new ReservationException(Reason.TRANSACTION_NOT_FOUND);
        }
        if (payment.status() != TransactionStatus.BOOKED) {
            throw new ReservationException(Reason.TRANSACTION_NOT_BOOKED);
        }
        if (payment.amount().cents() >= 0) {
            throw new ReservationException(Reason.TRANSACTION_NOT_SPENDING);
        }
        if (payment.noLongerReported()) {
            throw new ReservationException(Reason.TRANSACTION_REMOVED);
        }
        // A private expense of the bookkeeping tool (issue #173) is a payment like a bank row: it is of the private scope, so only a
        // private reservation can be closed against it.
        if (accounts.get(payment.accountId()).scope() != reservation.scope()) {
            throw new ReservationException(Reason.TRANSACTION_OUT_OF_SCOPE);
        }
    }

    private Reservation insert(String name, Scope scope, Money amount, LocalDate dueDate, boolean yearly, LocalDate anchorDate,
            Money anchorAmount, Long followsId) {
        KeyHolder key = new GeneratedKeyHolder();
        jdbc.sql("""
                insert into reservation (name, scope, amount_cents, due_date, yearly, anchor_date, anchor_cents, follows_id, created_at,
                    currency)
                values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)""")
                .params(name, scope.code(), amount.cents(), dueDate.toString(), yearly ? 1 : 0, anchorDate.toString(),
                        anchorAmount.cents(), followsId, now(), Regional.currency())
                .update(key);
        return get(key.getKey().longValue());
    }

    private String now() {
        return Instant.now(clock).toString();
    }

    private static void requireOpen(Reservation reservation) {
        requireOpen(reservation, Reason.CLOSED);
    }

    private static void requireOpen(Reservation reservation, Reason reason) {
        if (!reservation.isOpen()) {
            throw new ReservationException(reason);
        }
    }

    private static void requireScope(Scope scope) {
        if (scope == null) {
            throw new ReservationException(Reason.INVALID_SCOPE);
        }
    }

    private static String cleanName(String name) {
        String clean = name == null ? "" : name.strip();
        if (clean.isEmpty()) {
            throw new ReservationException(Reason.NAME_REQUIRED);
        }
        if (clean.length() > AccountService.MAX_NAME_LENGTH) {
            throw new ReservationException(Reason.NAME_TOO_LONG);
        }
        return clean;
    }

    private static void checkAmount(Money amount) {
        if (amount.cents() <= 0) {
            throw new ReservationException(Reason.AMOUNT_NOT_POSITIVE);
        }
        if (amount.cents() > Reserving.MAX_AMOUNT_CENTS) {
            throw new ReservationException(Reason.AMOUNT_TOO_LARGE);
        }
    }

    /** No earlier than today and at most 50 years ahead: with the amount limit, the build-up cannot overflow. */
    private static void checkDueDate(LocalDate dueDate, LocalDate today) {
        if (dueDate == null) {
            throw new ReservationException(Reason.DUE_DATE_REQUIRED);
        }
        if (dueDate.isBefore(today)) {
            throw new ReservationException(Reason.DUE_DATE_IN_PAST);
        }
        if (dueDate.isAfter(today.plusYears(Reserving.MAX_YEARS_AHEAD))) {
            throw new ReservationException(Reason.DUE_DATE_TOO_FAR);
        }
    }

    private static void checkReserved(Money reserved, Money amount) {
        if (reserved.cents() < 0 || reserved.cents() > amount.cents()) {
            throw new ReservationException(Reason.RESERVED_OUT_OF_RANGE);
        }
    }

    private static Reservation map(ResultSet rs, int row) throws SQLException {
        String followsText = rs.getString("follows_id");
        String transactionText = rs.getString("transaction_id");
        return new Reservation(rs.getLong("id"), rs.getString("name"), Scope.parse(rs.getString("scope")),
                Money.of(rs.getLong("amount_cents"), rs.getString("currency")), LocalDate.parse(rs.getString("due_date")),
                rs.getInt("yearly") == 1, LocalDate.parse(rs.getString("anchor_date")),
                Money.of(rs.getLong("anchor_cents"), rs.getString("currency")), followsText == null ? null : Long.valueOf(followsText),
                Instant.parse(rs.getString("created_at")), instant(rs.getString("changed_at")), instant(rs.getString("closed_at")),
                transactionText == null ? null : Long.valueOf(transactionText));
    }

    private static Instant instant(String text) {
        return text == null ? null : Instant.parse(text);
    }
}
