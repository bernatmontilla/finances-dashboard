# 126: savings goals on savings and investment accounts

First slice of #126 (plan #129, M5). Left out on purpose and filed apart: the goals on the wealth page (#285, needs #265) and goals in the
reviews plus a notification when a goal falls under water (#286, M6).

## What a goal is

`savings_goal` (migration `V28__savings_goals.sql`, a new table only) holds the owner's own entries: name, target (`target_cents` > 0), an
optional `target_date`, an optional `share_cents` and a `status` (`active`, `paused`, `reached`). `SavingsGoalService` is the only writer; no sync,
import, restore or migration touches it (hard rule 10). The backup is the whole database, so goals are in it without a format change; an older
backup (database version 27) restores with an empty table (`BackupServiceTest`). A goal moves no money and feeds no headline number: nothing
in `HeadlineService`, `BuildUp` or `Forecast` reads it (`GoalsPagesTest.goalsNeverChangeTheOverview` compares the overview and forecast with and without goals).

Goals can be on an account of kind savings or investment, of any source and scope, not the bookkeeping account. An archived account refuses
adding, changing, pausing, resuming and reopening a goal; its goals stay visible and can still be marked reached or removed. An account with a
goal that is not reached cannot change to another kind than savings or investment (`KIND_CHANGE_HAS_GOALS`), the same idea as `KIND_CHANGE_HAS_PUT_IN`.

## Progress is worked out, never stored

`finances.money.Saving` (pure, `long` only) works out progress, what is still needed, the whole percent, the monthly amount, "past its date",
the assigned total, the shortfall and what is not assigned. Months are counted as `Reserving.monthsLeft` counts them (now package-visible; its
behaviour is unchanged), because a goal mirrors a reservation: 500.00 of 1,000.00 with the date seven whole months ahead needs 71.43 a month (rounded up).

- Progress is the goal's **share**, or the newest balance for a goal without a share. A balance below zero counts as 0.
- A goal without a share takes the whole balance, so it can only be the one open goal of its account; a second goal is refused with a reason that
  names the fix (give the first goal a share). For the account totals such a goal holds the whole balance, so nothing is "not assigned".
- When a share is saved (create, edit, reopen) the shares of all open goals of the account (active and paused) may not add up to more than the newest
  balance (`SHARES_EXCEED_BALANCE`); with no balance only 0.00 or no share is accepted. Sums use `addExact`: an overflow is refused, never wrapped.
- An edit of an open goal that does not raise its share is never refused for the balance (found in review): on an under-water account the owner can rename a goal or lower
  its share, one goal at a time. Create and reopen keep the strict check.
- Later drops of the balance never change a share. They flag the account and its goals with a share as **under water** and the account page shows the
  shortfall. A deposit that brings the balance back removes the flag.
- A paused goal keeps its share and shows no monthly amount. A reached goal releases its share (it leaves the assigned total) and is history until
  the owner reopens it, which checks the share again. Reaching the target does not mark a goal reached by itself: it only shows "target met".
- A target date before today is refused when it is set or changed. A goal whose date passed with time stays open, is flagged and shows what is
  still needed but no monthly amount. At most `Reserving.MAX_YEARS_AHEAD` years ahead.

## Age (hard rule 9)

The progress of a goal is a balance, so it shows the date of the account's newest balance and the same `stale` fragment as the account page
(`FreshnessService.standing(account, newest)`). An account without a balance shows "no balance" and no progress figure, never a 0.00.

## Pages and the export

`/goals` (list, grouped by account, the form to add) and `/goals/{id}/edit` (change, pause or resume, reached or reopen, remove); the account page of a
savings or investment account shows its goals and what is not assigned. A goal id that does not exist is a 404 on edit and every POST (a goal is
addressed by its own id, so "a goal of another account" cannot be asked for). The data export zip ends with `savings_goals.csv` (stored columns
only, `docs/contracts/data-export-csv.md`).

## Differences from the spec

- The `AccountServiceTest` case for `KIND_CHANGE_HAS_GOALS` is in `SavingsGoalServiceTest` (it needs a goal), and the page is checked in `GoalsPagesTest`.
- Two small helper records were added next to the spec's files: `AccountGoals` (an account with its goals, totals and under-water flag) and `GoalViews` (formatting).
- The demo database writes its one past-dated goal straight to the table, because a date in the past cannot be typed in.
