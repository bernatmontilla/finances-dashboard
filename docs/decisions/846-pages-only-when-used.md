# 846: saving and budget pages only when they are used

*Plan* had six tabs and *Wealth* four, most of them empty for someone who first wants to see where the money goes. **Budgets**, **Reserved**,
**Advances**, **Savings goals** and **Runway** now have a link only when something is in them. Fixed costs, Income and Forecast stay: they are part of where
money goes and fill themselves.

- *In use* means that a row exists (`budget`, `reservation`, `split_advance`, `savings_goal`), also an ended or closed one: what the owner once entered never
  loses its link. Runway has nothing to enter; it comes with the first savings goal.
- *Settings, Appearance* has the switch: only the ones I use (the default), or all of them. The page also links to each hidden page, so starting a
  budget needs no switch: once it is saved, Budgets is in the menu.
- Hiding is about links only. Every address keeps working, so a bookmark or a notification does too, and a hidden page shows its own tab while it is open.
  *Plan* opens *Fixed costs* while *Budgets* is hidden.
- On *Today* the budgets card and the runway line follow the same rule. The reserved card already showed only with an open reservation.
- One read (`OptionalPages.shown`) per use, never cached, because a restore swaps the database under a running application. When it fails, every page keeps
  its link.
- Migration V68 adds `appearance.menu_pages`. An older backup restores and gets the default. The data export has it as the last column of `appearance.csv`, which the
  contract allows.
