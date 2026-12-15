# 850: long lists of payment choices are folded

The close page (`/reservations/{id}/close`), the change page (`/reservations/{id}/link`) and the match page
(`/fixed-costs/{id}/match`) listed 50 to 60 radios of equal weight. *Easy to read* rule 4 allows seven in view.

- `ChoiceFold.split(rows, preferred)` (finances.web) keeps the preferred rows (linked now, likely) in view, at most seven; with none
  preferred the first seven rows. The rest is one closed `<details class="details payments-more">` whose summary has the count
  (`payments.more`). Seven rows or fewer are never folded. The service order is unchanged; nothing is removed.
- The first radio is always in view, so the browser's `required` check never points into the closed fold; a pre-checked radio is never folded.
- Search results on the close page are shown whole (`ChoiceFold.whole`): they are what the owner asked for, 50 to a page with a pager (#54).
- One radio style: the match page uses the same `label.check.choice`, `choice-*` classes and the ✓ *Likely match* word as the close page
  (`paymentMatchChoice` and `paymentChoice` in `fragments.html`). A payment that marks another fixed cost stays disabled.
- The close page's search form has `data-submit="button"`: `app.js` does not hide its Search button and does not submit it on change
  (the transactions filter of #373 is unchanged). A keyboard user presses a visible Search button.
- The `<li th:replace>` of a list sits inside a `th:block th:each`: `th:replace` runs before `th:each` on the same element.
- Left out: search on the match page (#855), folding search result pages (#856).
