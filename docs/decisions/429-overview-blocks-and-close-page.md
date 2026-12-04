# 429: the overview's reservation and fixed-cost blocks and the close page in the new style

HTML, CSS and messages only. No figure, route, form field, stored row, migration, dependency or script changed (#313's pattern, applied to the places it left out).

- **Overview, reservations**: per scope the total reserved is large (`.scope-total`), and each open reservation is a row with the same bar as the
  reservations page (`progress-bar reserved`, `aria-hidden`; the words *Reserved X of Y*, the due date and *Overdue* sit beside it). The shared
  `reservationDue` fragment is unchanged (the close page still uses it).
- **Overview, fixed costs**: an overdue one carries a word with a sign (`fc-word attention` + `!`), like the state words of the fixed-costs table, instead of
  a plain `pending` span. The fold, the totals, the age and the stale mark stay as #385 placed them.
- **Close page**: the standing of the reservation is a card with the bar; the intro and the yearly note are behind a `?` (`help`, new name key
  `reservation.close.intro.name`); each payment is a bordered choice (`label.check.choice`) with its amount first and large, the rest as a muted detail
  line; the selected one gets an accent border besides the radio dot. *Likely match* has a sign (`reservation.close.likely.sign`), never colour alone.
  Field names, `data-shared`, the two *use paid* boxes and the CSS that swaps them are unchanged.
- No existing assertion changed. New: `OverviewPagesTest` (bar and large total on the overview) and `ReservationsPagesTest` (standing bar, help, choices).
