# 673: failure text in the Settings fetch lists at phone width

**Status:** done. **Issue:** #673, part of bundle #693.

## What it does

The failure text of a row in a `ul.runs` list (the bank sync runs and the fetches of the after-tax source) was a
`strong.error`, the global message box with a border and a 12 px vertical margin. At 360 px it wrapped over two lines
and its border cut through the date and trigger text of the same row. The private-expenses and business fixed costs
lists already used `source-status` (issue #117), the inline box that wraps without overlapping; the two other lists now
carry it too. The notifications list has no failure text.

## Decisions

- **One class, not a new rule.** `source-status` already says what is needed (`inline-block`, `max-width: 100%`,
  small vertical margin, `overflow-wrap: anywhere`); the idea in the issue (a new `.runs li` rule) would have repeated it.
- **Guard.** `RunListGuardTest` reads `settings.html` and refuses any element with the `error` class inside a
  `ul.runs` that lacks `source-status`, so a fifth list cannot bring the problem back.

## Assertions

No existing assertion was changed or removed.
