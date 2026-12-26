package finances.web;

import finances.money.Money;
import finances.outbound.NtfyAddress;
import finances.sync.NotificationKind;
import finances.sync.NotificationService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Set;

/**
 * What the settings page shows of the notification channel (issue #318): texts are message keys (the templates hold none), the age is shown as
 * every figure's is. The address of the channel and its token are never shown, only whether they are there, and a message is never shown, only
 * its kind and the time it was sent. Nothing here logs.
 */
final class NotificationViews {

    static final int SENT_SHOWN = 10;

    private static final Set<String> REASON_CODES = Set.of("not_configured", "token_unreadable", "timeout", "unreachable", "status", "unexpected", "iban");

    private NotificationViews() {
    }

    /** One message that was sent: when, and which kind (a message key). */
    record SentRow(String when, String kindKey) {
    }

    /** One kind the owner can switch. */
    record SwitchRow(String code, String labelKey, boolean enabled) {
    }

    /** The newest attempt when it failed: when, why (a message key) and the HTTP status of an answer that was not 2xx. */
    record FailureView(String when, String reasonKey, Integer status) {
        public boolean hasStatus() {
            return status != null;
        }
    }

    /**
     * The settings section. {@code lastSentAge} is when the newest message was sent (null when none was); {@code stale} and {@code failure} are set
     * only when the newest attempt failed: a channel with no recent messages is not stale, because weeks without an event are normal.
     */
    record Section(boolean configured, boolean https, boolean tokenPresent, boolean tokenOverPlainHttp, boolean include, boolean hostWarning,
            PrivateExpensesViews.AgeView lastSentAge, AccountViews.StaleView stale, FailureView failure, List<SentRow> sent,
            List<SwitchRow> switches, String thresholdPlain, String businessThresholdPlain, int digestDay, String digestTime, String noticeKey) {
        public boolean hasLastSent() {
            return lastSentAge != null;
        }

        public boolean hasFailure() {
            return failure != null;
        }

        public boolean hasSent() {
            return !sent.isEmpty();
        }

        public boolean hasSwitches() {
            return !switches.isEmpty();
        }

        public boolean hasNotice() {
            return noticeKey != null;
        }

        /** Whether the outcome is about the address: it is shown there. */
        public boolean phoneNotice() {
            return "notifications.notice.address".equals(noticeKey) || "notifications.notice.removed".equals(noticeKey);
        }

        /** Whether the outcome is of a test: it is shown at the button that was pressed. */
        public boolean testNotice() {
            return "notifications.notice.sent".equals(noticeKey) || "notifications.notice.failed".equals(noticeKey) || "notifications.notice.busy".equals(noticeKey);
        }

        /** Nothing was ever tried or sent. */
        public boolean nothingYet() {
            return lastSentAge == null && failure == null;
        }
    }

    /**
     * The part that sets up a phone (docs/decisions/phone-setup.md). {@code publicHost} is the server the button makes an address on, or null when there is
     * none; {@code channel} the address the owner set, or null. {@code open} unfolds the steps until a message arrived at this address, and right after a test.
     * {@code link} is how the box for a link starts: as it is now; {@code installed} whether there is also an address in the configuration.
     */
    record Phone(String publicHost, NtfyAddress.Channel channel, boolean open, boolean link, boolean installed) {
        /** The server the ntfy apps use when no other one is filled in. */
        private static final String SERVER_OF_THE_APPS = "ntfy.sh";

        public boolean own() {
            return channel != null;
        }

        public String otherServer() {
            return SERVER_OF_THE_APPS.equals(channel.url().getAuthority()) ? null : channel.server();
        }
    }

    static Phone phone(NotificationService service, boolean justTested) {
        NtfyAddress.Channel channel = service.address().channel().orElse(null);
        Instant since = service.address().since().orElse(null);
        Instant lastOk = service.status().newestOkAt();
        return new Phone(service.address().publicHost(), channel, justTested || lastOk == null || since == null || lastOk.isBefore(since),
                channel == null ? service.configuredLink() != null : channel.clickBase() != null, service.installed());
    }

    /**
     * The address this page was opened at, for a link in a message. A browser says it in {@code Origin} when it sends a form; the scheme cannot be seen in
     * another way behind a proxy, so without it there is no link (null) rather than a wrong one. {@link SameOriginFilter} let the request through, so it is this
     * site and no other.
     */
    static String dashboardAddress(String origin) {
        return origin != null && origin.matches("https?://.+") ? origin : null;
    }

    /** Only the outcomes of the buttons become a message: whatever else is in the address is ignored. */
    static String notice(String code) {
        if (code == null) {
            return null;
        }
        return switch (code) {
            case "sent", "failed", "busy", "saved", "address", "removed" -> "notifications.notice." + code;
            default -> null;
        };
    }

    static Section section(NotificationService service, Clock clock, String noticeKey) {
        if (!service.configured()) {
            return new Section(false, false, false, false, false, false, null, null, null, List.of(), List.of(), Money.zero().typed(), Money.zero().typed(), 7, "19:00", noticeKey);
        }
        ZoneId zone = clock.getZone();
        NotificationService.Status status = service.status();
        FailureView failure = service.failure().map(attempt -> failureView(attempt, zone)).orElse(null);
        List<SentRow> sent = service.lastSent(SENT_SHOWN).stream()
                .map(row -> new SentRow(BankViews.moment(row.sentAt(), zone), kindKey(row.kind()))).toList();
        List<SwitchRow> switches = NotificationKind.switchableKinds().stream()
                .map(kind -> new SwitchRow(kind.code(), kindKey(kind.code()), service.enabled(kind))).toList();
        NotificationService.DigestSchedule digest = service.digestSchedule();
        Instant lastOk = status.newestOkAt();
        return new Section(true, service.https(), service.tokenPresent(), service.tokenOverPlainHttp(), service.includeAmountsAndNames(),
                service.hostWarning(), lastOk == null ? null : PrivateExpensesViews.age(lastOk, LocalDate.now(clock), zone),
                failure == null ? null : new AccountViews.StaleView("notifications.stale.failed", null, failure.reasonKey()), failure, sent, switches,
                service.freeToSpendBelow().typed(), service.businessAvailableBelow().typed(), digest.day(), digest.time().toString(), noticeKey);
    }

    /** The failure of the newest attempt for the overview (issue #414), or null when there is none (or no channel is configured). */
    static FailureView failure(NotificationService service, ZoneId zone) {
        return service.failure().map(attempt -> failureView(attempt, zone)).orElse(null);
    }

    private static FailureView failureView(NotificationService.Attempt attempt, ZoneId zone) {
        return new FailureView(BankViews.moment(attempt.at(), zone), reasonKey(attempt.reason()), attempt.status());
    }

    /** Only a code this application names becomes a message key. */
    private static String reasonKey(String reason) {
        return "notifications.reason." + (REASON_CODES.contains(reason) ? reason : "unexpected");
    }

    private static String kindKey(String code) {
        return "notifications.kind." + NotificationKind.ofCode(code).map(NotificationKind::code).orElse("unknown");
    }
}
