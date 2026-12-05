# 334: total put in since the newest values

- The figure is `putInSince` of each account counted in the total gain, added up (deposits minus withdrawals dated after the day of
  the account's newest value). It is shown under *Put in* in the investments section and is not part of the gain: it counts once a
  newer value is entered (the footnote already says so).
- Accounts left out of the total (no value, or no flow on or before the value) add nothing, and are named as before.
- Nothing put in since is shown as 0.00, not hidden: it is a known figure. A sum that does not fit a `long` gives no figure.
