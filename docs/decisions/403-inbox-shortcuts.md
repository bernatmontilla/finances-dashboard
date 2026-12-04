# 403: keyboard shortcuts in the review inbox

## What and why

The inbox rows can be handled from the keyboard with the one local script (`static/app.js`, `arch-local-script.md`): Enter accepts the
row's suggestion, `1` to `9` choose one of the most used categories that fit the row, `s` leaves it uncategorised, `?` opens the help.
Every key presses a button or submits a form the server already rendered, so the page works the same without the script.

## Decisions

- **The focused row** is the `li` of the list (it has `tabindex="0"`, so it can be reached with Tab and clicked). Enter works only when the
  row itself has focus, so it never takes the Enter of a button or link inside the row; `s` and the digits work with focus anywhere in
  the row except in a field or a select. With focus in an input, select or textarea nothing happens (the spec's edge).
- **Most used** = active categories that fit the scope of the row's account, ranked by the number of rows that show them (a hand choice,
  a rule result under no hand choice, no "no category" mark and no split, and the parts of a split), then by name (case folded), then by
  id, at most nine (`MostUsed`, pure, unit tested; the counts are `CategoryService.rowsPerCategory`). Counting only what shows is the
  rule #351 gives usage; a hidden rule column does not make a category "used".
- **Digits are not stored.** The ranking is worked out on every page view, so the digits move when usage moves; the help lists the
  digits of the scopes that have a row on the page, rendered on the server. Each row carries the category ids in key order in
  `data-digits` (ids, no text a user reads), so the script holds no text and does no arithmetic.
- **A digit with no category** (fewer than nine fit) does nothing. A digit sets the row's select to that id and submits the row's own
  form, exactly the *Set* button: a hand choice, then the rule offer as after any hand choice.
- **Help** is `fragments :: helpWith` (the `help` fragment with a body after the sentence), shown only while the inbox has rows.

## Left out

Moving between rows with the keyboard (`j`/`k`): Tab does it. Remembering the focused row after a reload.
