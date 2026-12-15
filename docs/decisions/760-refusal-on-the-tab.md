# 760: a refused answer is shown on the To do tab

## Decision
A card of the To do tabs *Transfers*, *Fixed costs* and *Income* posts with `from=todo`. When the
service refuses the answer (nearly always because the card was out of date: the pair or the proposal
was answered already), the POST renders the tab itself with status 400 and the reason at the top, in
the existing `fragments :: error` box. The cards and the counts in the tab strip are drawn from the
data as it is now, so the stale card is gone.

## How
- The model of the three tabs moved from `ReviewController` into `ToDoTabs` (package-private
  component), the same move as `FixedCostGroups` in #743. This removes the reason #743 gave for
  leaving refusals on the source page (three controllers would have copied the model). The tab strip
  (`tabs(...)`) is shared with the Categorise views.
- `review-tab.html` shows the error box at the top of the section, with or without cards left.
- Error keys are the existing ones. No new route, no redirect carrying an error.
- Unchanged: a refusal without `from`, or with `from=page`, shows the source page as before; an
  unknown fixed cost is still 404; the add forms (`/income/new`, `/fixed-costs/new`) with
  `from=todo` still show the form again, because the typed fields would be lost.
- A refused POST stores nothing; a GET writes nothing. No figure changes.

## Changed assertions (the spec changes the behaviour)
- `TransfersPagesTest`: a refused transfer answer from the tab was status 200 on the proposals page;
  it is now status 400 on the tab (renamed `aRefusedAnswerFromTheToDoTabIsShownOnTheTabAndStoresNothing`).
- `FixedCostPagePagesTest`: the refused answer from the tab was the list (`contains("Fixed costs")`);
  it is now the tab (renamed `aRefusedAnswerFromTheToDoTabIsShownOnTheTab`).

## Left out
Refusals on the Categorise tab (#816). Undoing a rejection or excluding a charge from the tab (#808).
