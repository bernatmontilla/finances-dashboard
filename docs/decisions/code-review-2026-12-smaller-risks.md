# The smaller risks from the code review of 23 December 2026

The owner asked for these after the eight bugs (`code-review-2026-12-bugs.md`). There is no issue for them.

## 1. Another website cannot read the dashboard through the browser (`OwnAddressFilter`)

The dashboard has no login. A website can make its own name point to `127.0.0.1` or to a private address ("DNS rebinding"); the browser then sees
one site, so the website's script reads every page and passes the same-origin check of #46. Every request is now checked, reading and
static files too, before any page is made. It is answered when one of these holds:

- it has **no `Host`**, which no browser sends;
- it has **`Sec-Fetch-Site`**. By the Fetch Metadata specification browsers send it to a trustworthy address only (https, or this machine itself), and a script cannot
  set it. Tried with Chromium: to a name on plain http that points to this machine nothing was sent, also when the script tried to set it. On
  https the certificate has already shown that the name is ours, so a rebinding cannot get that far;
- the host is an **IP address**, **one word**, `localhost`, or ends in `.localhost`, `.local`, `.localdomain`, `.lan`, `.home`, `.home.arpa`, `.internal` or
  `.ts.net`: names a website cannot own;
- the host is in the new setting **`finances.web.allowed-hosts`**, or is the host of `finances.sync.redirect-url` or
  `finances.outbound.ntfy.click-base-url`, which already hold the dashboard's own address.

Why so many ways in: the app updates itself, so a check that is too strict would lock the owner out with nobody there. The ways it is reached in
`docs/install.md` all pass without a setting. What needs the setting is a public name over plain http, or over https with a browser from before
2023 that does not send the header.

- `/health` is answered on every name: it says the status and the version only, and `update.sh` and monitors read it.
- The refusal is a 403 in plain text. It is not the error page, because that has the menu with its counts. Nothing is logged.
- A setting that is not an address allows nothing and does not stop the application, for the same reason as above.
- Not a login: whoever can reach the address on the private network still sees everything, as `docs/install.md` says.

## 2. A balance typed earlier does not hide the bank's figure

The latest date won, whoever gave it. After linking an account, a balance typed today stood in front of the bank's of yesterday, and a bank account's
balance cannot be corrected by hand. Some banks date a balance by the last payment, so on a quiet account this could last for months.

For an account a bank feeds, a balance that was typed or imported **before the bank last reported, for a day the bank has not reached**, now waits
(`AccountService.AHEAD_OF_THE_BANK`). The account's balance is the bank's, with the bank's date. The typed row is not changed or removed: it is listed right after
the bank's newest one, is left out of the chart until the bank gets there, and is an ordinary earlier day from then on. Until the bank has
reported, and after the bank is detached, the newest date wins as before. When the bank repeats a figure that was already stored, it is
stored once more if something was typed in between for that day or a later one, because otherwise nothing would say that the bank was asked again.

## 3. A yearly reservation due on 29 February

The next round moved to 28 February and stayed there for good. It is now the 29th again in a leap year. The rounds before it (`follows_id`) tell
whether the 28th came from the 29th; one the owner put on the 28th stays there (in a leap year:
a round on the 28th that was changed). No migration.

**Not changed: a round closed more than a year late starts the next one already overdue.** #20 chose this on purpose and it is the safe side: the
overdue round keeps its whole amount reserved. Skipping it would show money as free to spend that may still have to be paid. The owner can close it or change its date.

## 4. The data folder is private however the app is started

The supplied service has `UMask=0077`; a start by hand has not, and then the database was readable for every user of the machine. A
folder the app creates is now for its own user only (`rwx------`), which covers everything in it. A folder that exists keeps its permissions, because a group may have been
let in on purpose (a backup user). When everybody can enter or list it, the app says so in the log at start, without the path.
