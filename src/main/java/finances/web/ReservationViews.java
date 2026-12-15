package finances.web;

import finances.accounts.ClosedReservation;
import finances.accounts.PaymentCandidate;
import finances.accounts.PaymentCandidatePage;
import finances.accounts.Reservation;
import finances.accounts.ReservationStanding;
import finances.accounts.ReservationSummary;
import finances.accounts.Scope;
import finances.accounts.Transaction;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import org.springframework.web.util.UriComponentsBuilder;

/**
 * What the reservations page and the overview show of reservations (issue #20): the figures come from
 * {@code ReservationService} and {@code finances.money.Reserving}; this class only formats them and picks message keys. It adds,
 * subtracts and compares no amounts, and nothing here logs.
 */
final class ReservationViews {

    private ReservationViews() {
    }

    /** An open reservation: its figures as of today. {@code perMonth} is null once it is due. */
    record Row(long id, String name, String amount, String dueDate, String reserved, String perMonth, boolean yearly, boolean overdue,
            int percent, CandidateRow proposal) {
        /** A row without a proposed payment: the overview, the edit page and the close page. */
        Row(long id, String name, String amount, String dueDate, String reserved, String perMonth, boolean yearly, boolean overdue,
                int percent) {
            this(id, name, amount, dueDate, reserved, perMonth, yearly, overdue, percent, null);
        }

        public boolean hasPerMonth() {
            return perMonth != null;
        }

        /** The payment proposed for closing it (issue #55), shown on the reservations page only; null everywhere else. */
        public boolean hasProposal() {
            return proposal != null;
        }

        /** The share of the amount that is reserved, for the bar, as a whole percent from 0 to 100; 0 when it cannot be worked out (issue #313). */
        public int bar() {
            return Math.max(0, Math.min(100, percent));
        }
    }

    /**
     * A closed reservation, kept for history. When it was closed against a payment (issue #51), {@code payment} says what was paid,
     * when and from which account, and {@code differenceKey} and {@code difference} say how it compares with the reserved amount
     * (the amount is without a sign; the key says more, less or exactly). Both are null without a payment.
     */
    record ClosedRow(long id, String name, String amount, String dueDate, String closedOn, boolean yearly, Payment payment,
            String differenceKey, String difference) {
        public boolean hasPayment() {
            return payment != null;
        }

        public boolean hasDifferenceAmount() {
            return difference != null;
        }
    }

    /** The payment a reservation was closed against. */
    record Payment(String paid, String date, String account, String counterparty) {
    }

    /** A payment the owner may close a reservation against; {@code likely} marks the ones close in amount and date. */
    record CandidateRow(long id, String date, String account, String counterparty, String description, String amount, boolean likely,
            boolean alreadyCloses) {
    }

    /**
     * The reservations of one scope. {@code reserved} is the total reserved so far (null when nothing is open) and {@code noNumber}
     * says that there is no business number for them to reduce (no after-tax source).
     */
    record Group(String slug, String labelKey, String reserved, List<Row> open, List<ClosedRow> closed, boolean noNumber) {
        public boolean hasOpen() {
            return !open.isEmpty();
        }

        public boolean hasClosed() {
            return !closed.isEmpty();
        }

        public boolean isEmpty() {
            return open.isEmpty() && closed.isEmpty();
        }
    }

    /** The open reservations whose payment was found (issue #747), in scope order and then row order: the decisions the page asks for. */
    static List<Row> decisions(List<Group> groups) {
        return groups.stream().flatMap(group -> group.open().stream()).filter(Row::hasProposal).toList();
    }

    static Row row(ReservationStanding standing) {
        return row(standing, null, null);
    }

    /** An open reservation with the payment proposed for closing it, or null for none (issue #55). */
    static Row row(ReservationStanding standing, Transaction proposed, LocalDate today) {
        Reservation r = standing.reservation();
        return new Row(r.id(), r.name(), r.amount().format(), DateText.longDate(r.dueDate()), standing.reserved().format(),
                standing.perMonth().map(m -> m.format()).orElse(null), r.yearly(), standing.overdue(), standing.percent().orElse(0),
                proposed == null ? null : candidateRow(new PaymentCandidate(proposed, true, false), today));
    }

    static ClosedRow closedRow(ClosedReservation closed, ZoneId zone) {
        Reservation r = closed.reservation();
        String closedOn = DateText.longDate(r.closedAt().atZone(zone).toLocalDate());
        if (!closed.hasPayment()) {
            return new ClosedRow(r.id(), r.name(), r.amount().format(), DateText.longDate(r.dueDate()), closedOn, r.yearly(), null, null, null);
        }
        var payment = closed.payment();
        String key = closed.difference().isZero() ? "reservation.difference.exact"
                : closed.difference().isNegative() ? "reservation.difference.less" : "reservation.difference.more";
        String difference = closed.difference().isZero() ? null : closed.difference().isNegative()
                ? closed.difference().negate().format() : closed.difference().format();
        return new ClosedRow(r.id(), r.name(), r.amount().format(), DateText.longDate(r.dueDate()), closedOn, r.yearly(),
                new Payment(closed.paid().format(), DateText.longDate(payment.bookingDate()), payment.accountName(), payment.shownCounterparty()),
                key, difference);
    }

    static CandidateRow candidateRow(PaymentCandidate candidate, LocalDate today) {
        var t = candidate.transaction();
        return new CandidateRow(t.id(), DateText.shortDate(t.bookingDate(), today), t.accountName(), t.shownCounterparty(), t.shownDescription(),
                t.amount().negate().format(), candidate.likely(), candidate.alreadyCloses());
    }

    /**
     * The search form of the close page (issue #54) as the owner typed it, and, once a search ran, the links to the page before and after.
     * {@code active} is false for the picker of recent payments, which has no pager.
     */
    record SearchView(boolean active, String q, String from, String to, boolean hasPrevious, boolean hasNext, String newerHref,
            String olderHref) {

        /** The picker of recent payments: an empty form, no search. */
        static final SearchView NONE = new SearchView(false, "", "", "", false, false, null, null);
    }

    /** The form as typed, for a search that was refused or has no pages to show. */
    static SearchView typed(String q, String from, String to) {
        return new SearchView(true, q, from, to, false, false, null, null);
    }

    /** The form as typed, with the links to the page before and after the one shown. */
    static SearchView searched(long reservationId, String q, String from, String to, PaymentCandidatePage page) {
        return new SearchView(true, q, from, to, page.hasPrevious(), page.hasNext(), searchHref(reservationId, q, from, to, page.page() - 1),
                searchHref(reservationId, q, from, to, page.page() + 1));
    }

    /** The address of a page of the search: only the parts that are set, and no page number for the first page. */
    static String searchHref(long reservationId, String q, String from, String to, int page) {
        UriComponentsBuilder builder = UriComponentsBuilder.fromPath("/reservations/" + reservationId + "/close");
        param(builder, "q", q);
        param(builder, "from", from);
        param(builder, "to", to);
        if (page > 0) {
            builder.queryParam("page", page);
        }
        return builder.build().encode().toUriString();
    }

    private static void param(UriComponentsBuilder builder, String name, String value) {
        if (!value.isBlank()) {
            builder.queryParam(name, value.strip());
        }
    }

    /** One scope of the reservations page: every open reservation (with its proposed payment, if any, by reservation id) and the closed ones. */
    static Group group(Scope scope, ReservationSummary summary, List<ReservationStanding> open, List<ClosedReservation> closed, ZoneId zone,
            boolean sourceConfigured, Map<Long, Transaction> proposals, LocalDate today) {
        return new Group(scope.code(), AccountViews.scopeKey(scope), summary.hasOpen() ? summary.reserved().format() : null,
                open.stream().map(standing -> row(standing, proposals.get(standing.reservation().id()), today)).toList(),
                closed.stream().map(r -> closedRow(r, zone)).toList(),
                scope == Scope.BUSINESS && !sourceConfigured);
    }

    /** One scope of the overview: the total reserved and the next ones due; nothing at all when no reservation is open. */
    static Group overview(Scope scope, ReservationSummary summary, boolean sourceConfigured) {
        return new Group(scope.code(), AccountViews.scopeKey(scope), summary.hasOpen() ? summary.reserved().format() : null,
                summary.next().stream().map(ReservationViews::row).toList(), List.of(), scope == Scope.BUSINESS && !sourceConfigured);
    }
}
