# #250: the close page keeps its checkboxes after a refused close

After a refused close (for example a paid amount over the maximum, #60) the close page is shown again with the two
"use the paid amount" boxes as the owner left them, not at their default.

- A box that is not ticked is not sent by the browser, so a blank `usePaid` / `usePaidShared` in the refused request means
  unticked. The controller passes both states to the page (`usePaidTicked`, `usePaidSharedTicked`); a fresh `GET` starts at the
  default (first box ticked, second not).
- Only the two boxes are kept. The picked payment is not: a refusal is usually about that payment, and the owner picks again.
- The server still decides which box counts (`ReservationService.closesAnother`, #60); this only changes what is drawn.
