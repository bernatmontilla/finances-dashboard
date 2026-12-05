# 452: net worth, savings goals and runway pages in the new style

- **Net worth page**: the key figure (net worth) in its own card first, then the runway line, then the chart, then the other
  sections as cards in the `.cards` grid of the overview (one column on a phone, two from 64 rem, three from 90 rem). The
  runway line stays between the net worth and the chart: the page tests of #127 pin that order, and the line is one sentence.
  The intros (page, chart, scopes, goals) are folded behind a `?`; nothing is removed.
- **Savings goals page**: the add form is folded behind its title and opens by itself when the form is shown again after an error.
- **Runway page**: the runway in months is the big figure of its card, the inputs of each figure (savings, average) are folded
  behind *Details*, the history of the last twelve month-ends and *What this estimate assumed* are folded. The runway chart
  is its own part (#294).
- Ids and message texts are unchanged, so no existing assertion changed.
