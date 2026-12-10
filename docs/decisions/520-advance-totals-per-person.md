# 520: totals per person on the Advances page

Part of bundle #641 (M8). Follow-up of #156.

## What was decided

- **`AdvanceService.totalsPerPerson`** is the one place that adds the open rests per person (a pure function over the advances, next to
  `totalOwed`, so the sums always add up to the total). A view adds nothing.
- **Same person = same name apart from case** (and surrounding spaces); the first (oldest) spelling is shown. A person with nothing open is left out.
  The list is largest first, then by name.
- **Where**: inside the *Owed to you* headline, under the total, so it carries the same age badge as the total (hard rule 9): both rest on the same rows.
- The list is shown whenever something is open; without anything open there is no list.

## Existing assertion changed

`AdvancesPagesTest`: the check that the table lists the oldest advance first now looks inside the table; the names also appear in the new list above
it, so the first occurrence on the page no longer says anything about the table. The check itself is the same.
