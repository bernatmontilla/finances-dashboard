# 851: warnings, main buttons, the "?" mark and tab strips look the same everywhere

First slice of the second batch of the hand check of #839 (rule 5 of *Easy to read* in `DESIGN.md`). The rest of the issue is filed apart: #860 (settings and bank
texts), #861 (two consents named alike in the demo), #862 (small texts and spots), #863 (date inputs).

- **One warning component.** `.notice.warning` draws the sign itself (`::before`, `\26A0`, in `--attention`, positioned absolutely inside a padded box so it
  also works for a `section` or `div` that holds headings) next to the amber bar and bold text it already had. The goal shortfall notice (goal form, the
  fragment, monthly review, wealth) is now `notice warning` and its message `goals.account.shortfall` lost its own sign; otherwise it would show two.
  `DesignGuardTest` reads the stylesheet and every template: no message used in a `notice warning` starts with a sign, and the four shortfall places are warnings.
  Tags (`.tag.warn`), `stale.mark` and the goal marks are not notices and are untouched.
- **Buttons follow *Button* and *A form*.** The one main action is `class="filled"` on `/review/several`, `/review/counterparty/<id>` ("Set on the ticked
  transactions") and `/fixed-costs/categories` (confirm). "Leave" is `outlined` (not the older name `secondary`). Cancel on the categories page is the plain
  `a.button`. `/history-cleanup/group/<id>` already matched.
- **The "?" mark.** The summary has `min-height: var(--tap)` and the shared rule gave it a block margin of `-var(--space-2)`, so the box of `details.help` was
  about 28 px high. `details.help > summary` now has `margin-block: 0`, so its whole 44 px box is there. The drawn circle (the `::before` pill) is unchanged.
  The stale mark and `data-badge` summaries keep their negative margin. `DesignGuardTest.theHelpMarkIsAFullTapTarget` reads it.
- **Business-fixed-costs card** on Settings uses the `help` fragment under its `h2`, like the after-tax and private-expenses cards; the plain intro paragraph is gone.
- **Tab strips.** `.tabs` shows a shadow at the edge where tabs are hidden, in CSS only: two covers with `background-attachment: local` hide two fixed
  shadows (`scroll`) while the row is scrolled to that end. No script, no motion, colours from `--bg` and `--text`. `app.js` (centre the current tab) is untouched.
- **A consent the bank ended before its end date.** `BankViews.endedEarly` is true when the consent has ended and its end date (in the clock's zone) is after
  today. The consent page and the account page then say `bank.consent.endedEarly` ("It ended before its end date of {0}.") instead of "It was valid until {0}.".
  An end date of today or earlier keeps the old line. The demo needed no change: its ended business consent now reads true.

## Test changes

- `WealthPagesTest` and `GoalsPagesTest` pinned `⚠ Under water by` (and `class="notice goal-shortfall"`); they now assert the text without the sign and
  `notice warning goal-shortfall` (the sign moved into the stylesheet).
- New assertions only otherwise: one `filled` button on the three pages, the help in the business card, the two consent lines (`StalePagesTest`).

Not checked here by eye: the shadow on a real phone (the owner swipes the Settings tabs after deploy).
