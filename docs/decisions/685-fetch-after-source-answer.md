# 685: A fetch starts right after the owner answers on a source change

Built from issue #685 (part of bundle #696), on top of `45-after-tax-source-change.md`, `626-business-fixed-costs-source-change.md` and
`681-private-expenses-source-change.md`. Release level: minor.

## What it does

When the owner answers the question a changed source address asks, one fetch of that source starts at once, in the background, instead of waiting for
the next daily run or *Sync now*:

- **Private expenses**: *Same source, go on fetching* and *Another source*. After *Another source* the fetch asks from the start of last year (the applied
  answer was forgotten), so what the new source lists comes back at once.
- **After-tax**: *Same source, keep the history* (from Settings or the business build-up page) and *Remove the old history*.
- **Business fixed costs**: *Same source, keep the list*. (This source has no second answer; the new source's next answer replaces the set-apart list.)

## Decisions

- **Only a real answer starts a fetch.** The controller starts it when the answer changed something (`keepSameSource()` returned true, `anotherSource()`
  returned 0 or more, the after-tax calls changed or removed at least one value, the set-apart list existed). A repeated post with nothing waiting
  starts nothing, so a double click makes one request.
- **The same call as every fetch.** `start(Trigger.USER)` of the source's service: through `finances.outbound`, the one-fetch-at-a-time flag, the
  usual removal guard, and a record in the fetch list. A failure or a guarded fetch shows as any other, in the fetch list and as the source's stale mark;
  the answer itself is never undone by it. No new trigger value (the `trigger` columns are check-constrained), no new column, no migration.
- **Not waited for.** The answer's redirect does not wait for the exchange (up to its 10 s cap); the owner sees the fetch list and the age of the figure
  change when it ends.
- **After-tax and business fixed costs never held fetching**, so their daily run had already fetched from the new address when the owner answers. The
  fetch right after the answer is therefore a refresh, not an unblocking; it is done anyway because the issue asks it for every source that asks the question.
- **Changed existing tests.** The answer tests of the three `…SourceChangePagesTest` classes now wait for the fetch the answer starts (a background fetch
  would otherwise race with their next assertion or the next test's clean-up) and point the fake source at an answer that keeps their assertions true
  (`another source` in the private-expenses test: the new source lists nothing yet, so *no longer reported* still holds). The spec changed that behaviour:
  before, an answer fetched nothing, so the after-tax test no longer asserts that the fetch list is unchanged after *Remove the old history* (one new
  fetch is expected), and the private-expenses *Another source* test no longer asserts that the state row is empty afterwards (the started fetch fills it).
- **A second answer while the fetch writes.** The after-tax answer is a plain transaction, so a second click while the first fetch is writing can meet
  SQLite's write lock. Idempotent repeats were already possible against the scheduled fetch; not changed here.

- **Label.** The fetch list shows these fetches as *Sync now* (the `user` trigger's text), though the owner pressed an answer button, not Sync now. A text of its own would need a new trigger value and a table rebuild (check constraints), so it is left as it is.

## Left out

Nothing.
