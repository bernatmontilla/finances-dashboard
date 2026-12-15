package finances.web;

import finances.accounts.AccountException;
import finances.accounts.AccountService;
import finances.accounts.ClosedReservation;
import finances.accounts.PaymentCandidatePage;
import finances.accounts.Reservation;
import finances.accounts.ReservationException;
import finances.accounts.ReservationService;
import finances.accounts.ReservationSummary;
import finances.accounts.Scope;
import finances.money.AmountFormatException;
import finances.money.Money;
import finances.sync.BusinessAvailableHistory;
import finances.sync.DailyHistory;
import finances.sync.HeadlineService;
import finances.sync.PrivateFreeToSpendHistory;
import jakarta.servlet.http.HttpServletResponse;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.server.ResponseStatusException;

/**
 * The reservations pages (issue #20). Rules live in {@code ReservationService} and {@code finances.money.Reserving}; this class
 * reads the forms, calls them and shows what they refuse as message keys. A refused form is shown again, filled in, with status
 * 400. Nothing here adds or compares amounts.
 */
@Controller
class ReservationsController {

    private static final Logger LOG = LoggerFactory.getLogger(ReservationsController.class);
    private static final List<String> SCOPE_CODES = List.of("private", "business");

    private final ReservationService reservations;
    private final AccountService accounts;
    private final HeadlineService headlines;
    private final BusinessAvailableHistory history;
    private final PrivateFreeToSpendHistory privateHistory;

    ReservationsController(ReservationService reservations, AccountService accounts, HeadlineService headlines,
            BusinessAvailableHistory history, PrivateFreeToSpendHistory privateHistory) {
        this.reservations = reservations;
        this.accounts = accounts;
        this.headlines = headlines;
        this.history = history;
        this.privateHistory = privateHistory;
    }

    /**
     * Records today's Business available and Private free to spend after a change that went through (issues #276, #601). A failure never
     * changes the answer: only the class of the exception is logged (hard rule 11), and the daily run records the day anyway.
     */
    private void record() {
        record(history, "Business available");
        record(privateHistory, "Private free to spend");
    }

    private static void record(DailyHistory recorder, String figure) {
        try {
            recorder.record();
        } catch (RuntimeException e) {
            LOG.warn("Recording {} after a reservation change failed ({}).", figure, e.getClass().getSimpleName());
        }
    }

    // ----- the list

    @GetMapping("/reservations")
    String list(Model model) {
        return listPage(model);
    }

    private String listPage(Model model) {
        boolean source = headlines.businessSourceConfigured();
        List<ReservationViews.Group> groups = new ArrayList<>();
        for (Scope scope : Scope.values()) {
            ReservationViews.Group group = ReservationViews.group(scope, reservations.summary(scope, 0), reservations.openStandings(scope),
                    reservations.closedWithPayments(scope), accounts.zone(), source, reservations.proposals(scope), accounts.today());
            if (!group.isEmpty()) {
                groups.add(group);
            }
        }
        model.addAttribute("groups", groups);
        model.addAttribute("decisions", ReservationViews.decisions(groups));
        model.addAttribute("yesValue", "yes");
        return "reservations";
    }

    // ----- one reservation: add, edit

    @GetMapping("/reservations/new")
    String newForm(Model model) {
        return form(model, null, "", "private", "", "", false, "");
    }

    @PostMapping("/reservations")
    String create(@RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String due,
            @RequestParam(defaultValue = "") String yearly, @RequestParam(defaultValue = "") String reserved, Model model,
            HttpServletResponse response) {
        try {
            reservations.create(name, Scope.parse(scope), Money.parse(amount), parseDate(due), !yearly.isBlank(),
                    reserved.isBlank() ? null : Money.parse(reserved));
            record();
            return "redirect:/reservations";
        } catch (ReservationException | AccountException | AmountFormatException e) {
            String view = refused(response, model, e, form(model, null, name, scope, amount, due, !yearly.isBlank(), reserved), "reservation");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField",
                        FieldErrors.firstBadAmount(new FieldErrors.Amount("amount", amount, false), new FieldErrors.Amount("reserved", reserved, true)));
            }
            return view;
        }
    }

    @GetMapping("/reservations/{id}/edit")
    String editForm(@PathVariable long id, Model model) {
        Reservation reservation = openOne(id);
        return form(model, reservation, reservation.name(), reservation.scope().code(), AccountsController.plainAmount(reservation.amount()),
                reservation.dueDate().toString(), reservation.yearly(), "");
    }

    @PostMapping("/reservations/{id}")
    String update(@PathVariable long id, @RequestParam(defaultValue = "") String name, @RequestParam(defaultValue = "") String scope,
            @RequestParam(defaultValue = "") String amount, @RequestParam(defaultValue = "") String due,
            @RequestParam(defaultValue = "") String yearly, Model model, HttpServletResponse response) {
        Reservation reservation = openOne(id);
        try {
            reservations.update(id, name, Scope.parse(scope), Money.parse(amount), parseDate(due), !yearly.isBlank());
            record();
            return "redirect:/reservations";
        } catch (ReservationException | AccountException | AmountFormatException e) {
            String view = refused(response, model, e, form(model, reservation, name, scope, amount, due, !yearly.isBlank(), ""), "reservation");
            if (e instanceof AmountFormatException) {
                model.addAttribute("errorField", FieldErrors.firstBadAmount(new FieldErrors.Amount("amount", amount, false)));
            }
            return view;
        }
    }

    @PostMapping("/reservations/{id}/reserved")
    String setReserved(@PathVariable long id, @RequestParam(defaultValue = "") String reserved, Model model, HttpServletResponse response) {
        Reservation reservation = openOne(id);
        try {
            reservations.setReserved(id, Money.parse(reserved));
            record();
            return "redirect:/reservations";
        } catch (ReservationException | AmountFormatException e) {
            return refused(response, model, e, form(model, reservation, reservation.name(), reservation.scope().code(),
                    AccountsController.plainAmount(reservation.amount()), reservation.dueDate().toString(), reservation.yearly(), reserved),
                    "reservation-reserved");
        }
    }

    // ----- close, reopen, remove

    /**
     * The payments an open reservation can be closed against, the likely ones first. With a phrase, a day or a page in the address
     * (issue #54) the page searches all booked spending of the scope up to today instead, newest first, a page at a time. A bad day is
     * shown again, filled in, with status 400 and no list.
     */
    @GetMapping("/reservations/{id}/close")
    String closeForm(@PathVariable long id, @RequestParam(defaultValue = "") String q, @RequestParam(defaultValue = "") String from,
            @RequestParam(defaultValue = "") String to, @RequestParam(defaultValue = "") String page, Model model,
            HttpServletResponse response) {
        Reservation reservation = openOne(id);
        if (q.isBlank() && from.isBlank() && to.isBlank() && page.isBlank()) {
            return closePage(model, reservation);
        }
        String errorKey = null;
        String errorField = null;
        LocalDate first = null;
        LocalDate last = null;
        try {
            first = day(from);
        } catch (DateTimeParseException e) {
            errorKey = "transactions.filter.error.from";
            errorField = "close-from";
        }
        try {
            last = day(to);
        } catch (DateTimeParseException e) {
            if (errorKey == null) {
                errorKey = "transactions.filter.error.to";
                errorField = "close-to";
            }
        }
        if (errorKey == null && first != null && last != null && first.isAfter(last)) {
            errorKey = "transactions.filter.error.dates";
            errorField = "close-from";
        }
        if (errorKey != null) {
            model.addAttribute("errorField", errorField);
            closeModel(model, reservation, true, false, ReservationViews.typed(q, from, to), ChoiceFold.whole(List.of()));
            return refused(response, model, errorKey, "reservation-close");
        }
        PaymentCandidatePage found = reservations.searchPayments(id, q, first, last, pageNumber(page));
        closeModel(model, reservation, true, false, ReservationViews.searched(id, q, from, to, found),
                ChoiceFold.whole(found.items().stream().map(c -> ReservationViews.candidateRow(c, accounts.today())).toList()));
        return "reservation-close";
    }

    private static LocalDate day(String typed) {
        return typed.isBlank() ? null : LocalDate.parse(typed.strip());
    }

    /** A page number from the address; anything that is not a number, and a negative one, is the first page. */
    private static int pageNumber(String typed) {
        try {
            return Math.max(0, Integer.parseInt(typed.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Closes a reservation. A blank {@code transaction} closes it without a payment, as before; otherwise it is closed against that
     * booked payment, and a refusal shows the list of payments again. For a yearly reservation the owner may ask that next year's round
     * takes the paid amount (issue #60): the page has two boxes and the one that counts is decided here, by whether another reservation
     * is already closed against the payment, so the browser's hidden box never decides.
     */
    @PostMapping("/reservations/{id}/close")
    String close(@PathVariable long id, @RequestParam(defaultValue = "") String transaction,
            @RequestParam(defaultValue = "") String usePaid, @RequestParam(defaultValue = "") String usePaidShared, Model model,
            HttpServletResponse response) {
        Reservation reservation = found(id);
        try {
            Long payment = transaction.isBlank() ? null : parseTransaction(transaction);
            boolean usePaidAmount = false;
            if (payment != null && reservation.isOpen() && reservation.yearly()) {
                usePaidAmount = !(reservations.closesAnother(id, payment) ? usePaidShared : usePaid).isBlank();
            }
            reservations.close(id, payment, usePaidAmount);
            record();
            return "redirect:/reservations";
        } catch (ReservationException e) {
            // The boxes stay as the owner left them (issue #250): an unticked box is not sent, so blank means unticked.
            return refused(response, model, e,
                    reservation.isOpen() ? closePage(model, reservation, !usePaid.isBlank(), !usePaidShared.isBlank()) : listPage(model));
        }
    }

    @PostMapping("/reservations/{id}/reopen")
    String reopen(@PathVariable long id, Model model, HttpServletResponse response) {
        found(id);
        try {
            reservations.reopen(id);
            record();
            return "redirect:/reservations";
        } catch (ReservationException e) {
            return refused(response, model, e, listPage(model));
        }
    }

    @PostMapping("/reservations/{id}/remove")
    String remove(@PathVariable long id, Model model, HttpServletResponse response) {
        found(id);
        try {
            reservations.remove(id);
            record();
            return "redirect:/reservations";
        } catch (ReservationException e) {
            return refused(response, model, e, listPage(model));
        }
    }

    // ----- change or remove the link of a closed reservation (issue #53)

    /** The page that moves the link of a closed reservation to another payment, or removes it; an open or unknown reservation is 404. */
    @GetMapping("/reservations/{id}/link")
    String linkForm(@PathVariable long id, Model model) {
        return linkPage(model, closedOne(id));
    }

    /** A blank {@code transaction} removes the link; a refusal shows the page again with its reason and status 400. */
    @PostMapping("/reservations/{id}/link")
    String link(@PathVariable long id, @RequestParam(defaultValue = "") String transaction, Model model, HttpServletResponse response) {
        Reservation reservation = closedOne(id);
        try {
            reservations.changePayment(id, transaction.isBlank() ? null : parseTransaction(transaction));
            return "redirect:/reservations";
        } catch (ReservationException e) {
            return refused(response, model, e, linkPage(model, reservation));
        }
    }

    private String linkPage(Model model, Reservation reservation) {
        ClosedReservation closed = reservations.closedWithPayments(reservation.scope()).stream()
                .filter(each -> each.reservation().id() == reservation.id()).findFirst()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        model.addAttribute("reservation", reservation);
        model.addAttribute("closedRow", ReservationViews.closedRow(closed, accounts.zone()));
        model.addAttribute("hasLink", reservation.transactionId() != null);
        model.addAttribute("currentId", reservation.transactionId());
        model.addAttribute("candidates", ChoiceFold.split(
                reservations.paymentCandidates(reservation.id()).stream().map(c -> ReservationViews.candidateRow(c, accounts.today())).toList(),
                ReservationViews.CandidateRow::likely,
                c -> reservation.transactionId() != null && c.id() == reservation.transactionId()));
        return "reservation-link";
    }

    // ----- pages and helpers

    private String closePage(Model model, Reservation reservation) {
        return closePage(model, reservation, true, false);
    }

    /** The close page; the two "use the paid amount" boxes start ticked as given (the first by default, the second never). */
    private String closePage(Model model, Reservation reservation, boolean usePaidTicked, boolean usePaidSharedTicked) {
        closeModel(model, reservation, usePaidTicked, usePaidSharedTicked, ReservationViews.SearchView.NONE,
                ChoiceFold.split(reservations.paymentCandidates(reservation.id()).stream()
                        .map(c -> ReservationViews.candidateRow(c, accounts.today())).toList(), ReservationViews.CandidateRow::likely));
        return "reservation-close";
    }

    private void closeModel(Model model, Reservation reservation, boolean usePaidTicked, boolean usePaidSharedTicked,
            ReservationViews.SearchView search, ChoiceFold<ReservationViews.CandidateRow> candidates) {
        model.addAttribute("reservation", reservation);
        model.addAttribute("yesValue", "yes");
        model.addAttribute("usePaidTicked", usePaidTicked);
        model.addAttribute("usePaidSharedTicked", usePaidSharedTicked);
        model.addAttribute("standing", ReservationViews.row(reservations.standing(reservation)));
        model.addAttribute("search", search);
        model.addAttribute("candidates", candidates);
    }

    private static long parseTransaction(String transaction) {
        try {
            return Long.parseLong(transaction.strip());
        } catch (NumberFormatException e) {
            throw new ReservationException(ReservationException.Reason.TRANSACTION_NOT_FOUND);
        }
    }

    private String form(Model model, Reservation reservation, String name, String scope, String amount, String due, boolean yearly,
            String reserved) {
        model.addAttribute("reservation", reservation);
        model.addAttribute("standing", reservation == null ? null : ReservationViews.row(reservations.standing(reservation)));
        model.addAttribute("name", name);
        model.addAttribute("scope", scope);
        model.addAttribute("amount", amount);
        model.addAttribute("due", due);
        model.addAttribute("yearly", yearly);
        model.addAttribute("reserved", reserved);
        model.addAttribute("scopes", SCOPE_CODES);
        model.addAttribute("yesValue", "yes");
        model.addAttribute("today", accounts.today().toString());
        return "reservation-form";
    }

    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view) {
        return refused(response, model, errorKey(e), view);
    }

    /** The same, and the field of {@code form} the reason belongs to (issue #651), so the page marks it and the box on top links to it. */
    private String refused(HttpServletResponse response, Model model, RuntimeException e, String view, String form) {
        model.addAttribute("errorField", FieldErrors.field(form, errorKey(e)));
        return refused(response, model, e, view);
    }

    private String refused(HttpServletResponse response, Model model, String errorKey, String view) {
        model.addAttribute("error", errorKey);
        response.setStatus(HttpStatus.BAD_REQUEST.value());
        return view;
    }

    static String errorKey(RuntimeException e) {
        if (e instanceof ReservationException reservation) {
            return "error.reservation." + reservation.reason().name().toLowerCase(Locale.ROOT);
        }
        return AccountsController.errorKey(e);
    }

    private Reservation found(long id) {
        return reservations.find(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** A closed reservation is not edited: it is reopened first. */
    private Reservation openOne(long id) {
        Reservation reservation = found(id);
        if (!reservation.isOpen()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return reservation;
    }

    /** Only a closed reservation has a payment to change; an open one is closed against one instead. */
    private Reservation closedOne(long id) {
        Reservation reservation = found(id);
        if (reservation.isOpen()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        return reservation;
    }

    private static LocalDate parseDate(String date) {
        if (date.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(date.strip());
        } catch (DateTimeParseException e) {
            throw new ReservationException(ReservationException.Reason.DUE_DATE_INVALID);
        }
    }
}
