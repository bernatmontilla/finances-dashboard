# 408: the stale mark on the budgets' on-track sentence itself

The owner's answer (planning round 5): when what the budgets rest on is stale, the *Stale* mark goes on the overview's "All budgets are on track." sentence itself, with the
same wording and the same mark as everywhere (the `stale` fragment): one rule for stale.

- The sentence is now `<div id="budgets-on-track" class="on-track-line">` (a `<p>` cannot hold the `<details>` of the mark): the words, then the mark when
  `budgetBasis.stale` is set. The mark is the one of every other figure, so its reason opens on tap or hover as before. Nothing is added when the basis is fresh.
- The basis line under it (what the spending rests on, with its age and its own mark) is unchanged: hard rule 9 wants the age shown, and the existing
  assertions about it hold. The two marks say the same thing at two places on purpose: the sentence is the claim, the line is where the claim comes from.
- The sentence appears only in the on-track state; with a budget near or over its limit the attention list shows and there is no such sentence to mark.
- No calculation, no message, no route changed; new test in `OverviewPagesTest`, no assertion changed.
