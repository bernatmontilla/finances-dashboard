package finances.web;

import finances.money.Freshness;
import finances.sync.PrivateExpensesFetchRow;
import finances.sync.PrivateExpensesReason;
import finances.sync.PrivateExpensesService;
import finances.sync.PrivateExpensesSourceChange;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * What the pages show of the private-expenses source (issue #117): texts are message keys (the templates hold none), the age is shown as
 * every figure's is. The address of the source and its token are never shown, only whether they are there. Nothing here logs.
 */
final class PrivateExpensesViews {

    static final int FETCHES_SHOWN = 10;

    private PrivateExpensesViews() {
    }

    /** When what is stored is as of: a day for the tooltip and one short phrase ({@code age.todayAt}, {@code age.yesterdayAt}, {@code age.days}). */
    record AgeView(String date, String ageKey, long ageDays, Object ageArg) {

        public ShortAge shortAge() {
            return ShortAge.of(ageDays);
        }

        /** The list is as of the source's own moment: there is no note about where the age comes from. */
        public boolean hasAgeNote() {
            return false;
        }
    }

    /**
     * The source changed its address and fetching is held (issue #681): the count of expenses stored from the earlier source and the local date of
     * the answer they came from. The address, the host and the fingerprint are never in it.
     */
    record SourceChange(int count, String date) {
    }

    /**
     * One fetch: how it was started and how it ended, with the counts of one that went well. {@code earlierSource} (issue #681): it was made from an
     * address that is not the configured one any more.
     */
    record FetchRow(String when, String triggerKey, String outcome, String reasonKey, String field, boolean olderNote, int added, int updated,
            int removed, int restored, int wouldRemove, boolean earlierSource) {
        public boolean ok() {
            return "ok".equals(outcome);
        }

        public boolean guarded() {
            return "guarded".equals(outcome);
        }

        public boolean failed() {
            return "failed".equals(outcome);
        }

        public boolean hasField() {
            return field != null;
        }
    }

    /** The settings section. {@code last} is the newest fetch (null when none), {@code wouldRemove} the size of the removal held back (null when none is). */
    record Section(boolean configured, boolean https, boolean tokenPresent, boolean tokenOverPlainHttp, AgeView age, AccountViews.StaleView stale,
            FetchRow last, long splitMismatches, Integer wouldRemove, List<FetchRow> fetches, String noticeKey,
            SourceChange sourceChange) {
        public boolean hasSourceChange() {
            return sourceChange != null;
        }

        public boolean hasAge() {
            return age != null;
        }

        public boolean hasLast() {
            return last != null;
        }

        public boolean hasSplitMismatches() {
            return splitMismatches > 0;
        }

        public boolean hasHeldBack() {
            return wouldRemove != null;
        }

        public boolean hasFetches() {
            return !fetches.isEmpty();
        }

        public boolean hasNotice() {
            return noticeKey != null;
        }
    }

    /** The one line of the transactions page: how old the stored list is, and whether it is stale. */
    record Line(AgeView age, AccountViews.StaleView stale, boolean sourceChanged) {

        /** Out of date, or the source changed: the line stands above the list; otherwise it is only an age and stands under it. */
        public boolean needsALook() {
            return stale != null || sourceChanged;
        }
    }

    /** Only the outcomes of the three buttons become a message: whatever else is in the address is ignored. */
    static String notice(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "ok", "failed", "busy", "sourcechanged" -> "privateexpenses.notice." + code;
            case "kept" -> "privateexpenses.sourceChanged.done.kept";
            case "another" -> "privateexpenses.sourceChanged.done.another";
            case "none" -> "privateexpenses.sourceChanged.done.none";
            default -> null;
        };
    }

    static Section section(PrivateExpensesService service, Clock clock, String noticeKey) {
        if (!service.configured()) {
            return new Section(false, false, false, false, null, null, null, 0, null, List.of(), noticeKey, null);
        }
        ZoneId zone = clock.getZone();
        List<FetchRow> fetches = service.recentFetches(FETCHES_SHOWN).stream().map(row -> fetch(row, zone)).toList();
        Optional<Instant> asOf = service.appliedAsOf();
        return new Section(true, service.https(), service.tokenPresent(), service.tokenOverPlainHttp(),
                asOf.map(moment -> age(moment, LocalDate.now(clock), zone)).orElse(null), stale(service), fetches.isEmpty() ? null : fetches.getFirst(),
                service.splitMismatches(), service.wouldRemove().orElse(null), fetches, noticeKey, sourceChange(service, zone));
    }

    /** The notice about a held source, or null when there is none (always null with no source configured). Local date in {@code zone}. */
    static SourceChange sourceChange(PrivateExpensesService service, ZoneId zone) {
        return service.sourceChange().map(change -> sourceChange(change, zone)).orElse(null);
    }

    static SourceChange sourceChange(PrivateExpensesSourceChange change, ZoneId zone) {
        return new SourceChange(change.count(), DateText.longDate(change.asOf().atZone(zone).toLocalDate()));
    }

    /** The age line of the transactions page: only with a configured source that has stored something (nothing about it shows otherwise). */
    static Line line(PrivateExpensesService service, Clock clock) {
        if (!service.configured() || !service.hasStored()) {
            return null;
        }
        Optional<Instant> asOf = service.appliedAsOf();
        if (asOf.isEmpty()) {
            return null;
        }
        return new Line(age(asOf.get(), LocalDate.now(clock), clock.getZone()), stale(service), service.sourceChange().isPresent());
    }

    /** Why what is stored is stale: a held-back answer says how many expenses it would remove, anything else as every source's figure. */
    static AccountViews.StaleView stale(PrivateExpensesService service) {
        Freshness.Stale stale = service.standing().orElse(null);
        if (stale == null) {
            return null;
        }
        if (stale.reason() == Freshness.Reason.SOURCE_FAILED && PrivateExpensesReason.WOULD_REMOVE.code().equals(stale.detail())) {
            return new AccountViews.StaleView("stale.reason.would_remove", service.wouldRemove().orElse(0).longValue(), null);
        }
        return AccountViews.stale(stale);
    }

    /** "today 06:00", "yesterday 06:00" or "3 days ago", from the moment the source calculated the list. */
    static AgeView age(Instant asOf, LocalDate today, ZoneId zone) {
        LocalDateTime moment = LocalDateTime.ofInstant(asOf, zone);
        long days = Math.max(0, ChronoUnit.DAYS.between(moment.toLocalDate(), today));
        if (days > 1) {
            return new AgeView(DateText.longDate(moment.toLocalDate()), "age.days", days, days);
        }
        return new AgeView(DateText.longDate(moment.toLocalDate()), days == 0 ? "age.todayAt" : "age.yesterdayAt", days, BankViews.time(asOf, zone));
    }

    private static FetchRow fetch(PrivateExpensesFetchRow row, ZoneId zone) {
        String reasonKey = row.ok() ? (row.olderNote() ? "privateexpenses.reason.older_than_known" : null) : "privateexpenses.reason." + reasonCode(row.reason());
        return new FetchRow(BankViews.moment(row.startedAt(), zone), "privateexpenses.trigger." + triggerCode(row.trigger()), row.outcome(), reasonKey,
                row.reasonField(), row.olderNote(), row.added(), row.updated(), row.removed(), row.restored(), row.wouldRemove(), row.earlierSource());
    }

    private static String triggerCode(String trigger) {
        return switch (String.valueOf(trigger)) {
            case "scheduled", "user", "full", "confirm" -> trigger;
            default -> "test";
        };
    }

    /** Only a code this application names becomes a message key. */
    private static String reasonCode(String reason) {
        PrivateExpensesReason known = PrivateExpensesReason.ofCode(reason);
        return known == null ? "unexpected" : known.code();
    }
}
