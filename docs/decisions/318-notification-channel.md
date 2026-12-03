# 318: the notification channel (ntfy)

Row of M6 *simple and clear*. The design is `arch-notifications-ntfy.md`; this file records what was decided in building the channel. No
real kind of notification is sent yet: each later M6 row adds its kind to `NotificationKind`, a builder to `NotificationMessages` and a
fixture to `NotificationPrivacyTest`.

## What was built

- **One client.** `finances.outbound.NtfyClient` (with `NtfyToken`, `NtfyException`) is the only code that posts to ntfy: `POST <url>`, the
  text as a UTF-8 body, `Title` as an RFC 2047 encoded word (so a label the owner typed with any character works), `Priority` 1 to 5, `Click`
  (base plus page path) only when `finances.outbound.ntfy.click-base-url` is set, `Authorization: Bearer` when `secrets/ntfy-token` has a
  token. No redirect is followed; the whole exchange has 10 s (`HttpClient.sendAsync` with the discarding body handler, waited for until one
  deadline, so a slow body counts too); any 2xx is success. The reasons are `not_configured`, `token_unreadable`, `timeout`, `unreachable` and
  `status`; no exception holds the address, the token, the title or the text.
- **Configuration.** Both properties are checked at start like `PrivateExpensesClient`; the message names the property, never the value. The
  click base loses trailing slashes before it is checked. Both are added properties and the token an added secrets file, so the change is
  backwards compatible (hard rule 4).
- **Domain in `finances.sync`**, next to `AfterTaxService`, so that later rows stay under the `risk:high` globs and `.github/labeler.yml` is not
  touched: `NotificationKind`, `NotificationMessage`, `NotificationMessages`, `NotificationService`.
- **Store, `V34__notifications.sql`.** `notification_settings` (one row, the include switch, off), `notification_switches` (a kind with no row is
  on), `notification_sent` (unique per kind and subject; the subject is ids and periods only) and `notification_attempts` (a code per try,
  pruned to the newest 20). The first two are owner-entered and are in the backup (the whole file) and the export (`notification_settings.csv`,
  `notification_switches.csv`, entries 34 and 35; the first 33 are unchanged and the contract stays at version 1). The sent and attempt
  records say what left the machine, are not owner-entered, and are not in the export.
- **`NotificationService.send`** never throws. Order: configured, switched on, already sent (only for a kind that is once per event), POST with no
  database transaction open, then one short transaction that stores the sent event (only after a 2xx) and the attempt. A failed send stores
  nothing in `notification_sent`, so the event is tried again next time. Sends are serialised by a lock; *Send a test* uses `tryLock` and answers
  *busy* when a send is running. A failure logs only the kind and the status or reason code. Nothing is cached, because a restore swaps the
  database file.
- **Settings, Notifications** (`#notifications`, with a hub link): whether a channel is configured, the age of the last message sent with the
  age badge, the red stale mark with the reason and time when the newest attempt failed, *Send a test*, the include switch with the note that
  labels are sent as typed, the host warning, the last ten sent (kind and time only). Without a channel the section says so and has no button
  or form. A channel with no recent messages is not stale by age: weeks without an event are normal, only a failed newest attempt marks it.
- **Message texts** are in `messages.properties` (`notification.test.*`) like every text a person reads, read by `NotificationMessages` through
  `ResourceBundle`, so a unit test builds them without the web layer. A title is cut to 100 characters and a text to 1,000 (code points, ending
  with an ellipsis); `NotificationMessage` refuses anything longer, so no path can exceed the limits.

## Assumptions

- **Private host.** `NotificationService.privateHost` decides by name only, with no DNS lookup: loopback or `localhost`; an IPv4 address in 10/8,
  172.16/12, 192.168/16 or 100.64/10; an IPv6 address in fc00::/7 or `::1`; a name of one label; a name ending in `.local`, `.lan`, `.internal`,
  `.home.arpa` or `.ts.net`. Anything else warns, when the include switch is on. The warning is never a refusal.
- **A token over plain http** warns unless the host is this machine, as `AfterTaxService.tokenOverPlainHttp` does.
- **The test message** is listed in the last ten sent and is not once per event, so the button can be pressed again. Its subject is the moment.
- **Kind switches default to on.** The form posts the checked kinds; a kind that is unknown or not switchable answers 400 and stores nothing. No
  kind is switchable yet, so the form has only the include switch today.
- **Testing a once-per-event, switchable kind before one exists.** `TEST` is neither, and the spec's tests need both. `NotificationService` takes the
  two rules as predicates in a package-private constructor; the application passes the flags of `NotificationKind`, a test passes others, so the
  machinery (switch, once per event, backup) is tested now without a made-up production kind.
- **The sent and attempt records are not exported**, because they record what left the machine and are not data the owner entered. They can be
  added at the end later, backwards-compatibly.
- **The install guide uses `https://example.com/...`**, not `ntfy.example.com`: `GuardTest` allows the host `example.com` exactly, and that
  test is not loosened.
- **A send whose record cannot be stored** (the database stayed busy after the POST) returns `FAILED` although ntfy has the message; the event is
  then tried again. A repeated message is the lesser harm than a missed one.

## Not done here

Every real kind and the scheduler that checks for events; a Notifications entry in the menu itself (#353); a runtime guard that refuses a message
matching an IBAN pattern; demo data with a sent notification.
