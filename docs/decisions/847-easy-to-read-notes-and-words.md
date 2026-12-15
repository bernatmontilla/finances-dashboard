# 847: Easy to read rules 3 and 6 on the pages the hand check named

Source: the hand check of #839 (`839-accessibility-check.md`). Text and markup only: no figure, calculation or route changed.

## What was decided

- **Rule 3, fold and don't delete.** A long note keeps its first one or two sentences in view and the rest moves into a
  `<details class="details">` in the same place, so nothing is lost and the existing `contains(...)` assertions that read the page still pass.
  - /settings/backup: the secrets note keeps "bank links must be renewed" and "only you can read"; the install-guide sentence is folded. Export
    keeps what it is and "cannot be restored"; the list of kinds is folded. Restore keeps the replace-and-confirm sentences; "one restore can be undone" is folded.
  - /income: *Paid by the business* keeps its first two sentences; the other two (transfers, name and expected amount) are folded in the row.
  - Gap boxes (/forecast average gaps, `.runway-gaps` on /runway and /wealth through `runwayBasisOnly`, `section#incomplete` of the two reviews):
    the heading and the one intro sentence stay in view, the per-account list folds under "Which accounts, and why". The *incomplete* and *stale*
    marks on the figures are untouched, so no figure lost its age (hard rule 9).
  - /settings/bank/consents/1 `bank.offer.attachHint` is two sentences (the reason a CSV row cannot be matched was dropped).
  - /history-cleanup: the progress line comes first, then the intro; "Using this page is optional" is a "?".
- **Rule 6, a "?" beside the word.** The visible strings are unchanged, so the tests that assert them still pass:
  Today `#runway-line` (the existing `runway.what`), `.headline-buildup` (`today.buildUp.what`), the account page's balance type (`bank.balance.type.what`,
  "(CLBD)" stays visible) and every "(plain http)" line of /settings/sources and /settings/notifications (`http.plain.what`; an https line has none).
  A `help` is never inside a form.
- /settings/notifications is included although the issue names only /settings/sources: it is the same word.

## Changed assertions

None. Existing assertions were not changed or loosened. The new test is `DemoDataTest.longNotesKeepTwoSentencesInViewAndProductWordsAreExplainedWithAHelp`
(its sentence count includes notice paragraphs).

## Left out

Filed separately: #864 (rule 3, other pages), #865 (rule 6, other pages), #866 (a guard test over every page).
