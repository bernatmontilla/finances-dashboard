# 243: reservations in the monthly review

- What a reservation has reserved is never stored: it keeps one anchor (a day and an amount) and the rest is
  worked out. An edit moves the anchor, so the schedule of an earlier month is gone. `Reserving.buildIn` therefore
  says what a month built up only when the anchor is on or before the first day of the month, or when the anchor is
  the day the reservation was created and that day is inside the month (it began the month at nothing). For any
  other month the review lists the reservation as *Not known* with a one-line reason and **no figure**: no
  guess, as hard rule 9 asks for figures that are honest about what they rest on.
- The anchor must be **before** the first day of the month: an edit on the first day moved the start of that month
  (the amount at the end of the day before is gone), so that month is *Not known*.
- A reservation created in the month began it at nothing, so money reserved at creation counts as built up in that
  month. The review follows a reservation by its current scope, so one moved between scopes later appears in the
  months of its present scope only.
- Built up in a month is the amount at the end of its last day minus the amount at the end of the day before its
  first day, so the twelve months of a reservation add up to its amount with nothing lost between months.
- Open at the end of the month: created by then and not closed by then. A reservation that was closed and reopened is
  open again and cannot be told apart from one never closed; a removed reservation is gone. Both are stated in
  the record's comment and are the limits of keeping no history.
- Closed in the month reuses `closedWithPayments` and the closed row of the reservations page: what was paid,
  from which account, and the difference to the amount the reservation has now. Nothing is adjusted by it.
- Private scope only, like the rest of the page. Reservations are the owner's own entries, so they carry no source
  age; the payment of a closed one is a booked transaction with its date.
- Shown only: no figure of the review changes.
