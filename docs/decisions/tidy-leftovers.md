# Small leftovers: shorter explanations and pages at very large letters

Part of the tidy-up the owner chose (December 2026); what is left of #857, #860, #862, #864 and #871.

- **Explanations.** At most two sentences stand in view on the forms (the rule of
  `847-easy-to-read-notes-and-words.md`). What a page already shows by itself is no longer said ("Every
  row is ticked"). The confirmation of deleting a rule keeps three: each says what happens to a
  different group of transactions, and it is read once, before something is lost.
- **Very large letters.** Below 18rem of width (a 360 px phone at 200%) cards and controls give up
  padding, titles and review figures shrink to the width, and what stood side by side stands under
  each other. Before, "Repeating" and "€28,250.00" broke in the middle. A media query in rem follows the
  letter size of the browser, so nothing changes at a normal size. A word that does not fit in the width
  ("Business-fixed-costs", "Subscriptions" beside its dot) still breaks: cutting it off would be worse.
- **Transfer proposals.** *Not a pair* is the plain button and *Pair* the outlined one, as on the other
  proposal pages, and the way back is a link at the top.
- **Not done:** a long choice in a `select` is still cut by the browser at its edge. An ellipsis there is
  a cut-off without an opener, which the guard of #109 refuses; the whole text shows when it opens.
