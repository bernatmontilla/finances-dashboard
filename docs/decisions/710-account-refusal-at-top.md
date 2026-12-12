# #710: a refusal of a folded form on the account page is shown at the top as well

- Every folded form of the account page (a manual balance, an investment's deposits and withdrawals, the debt terms, the lender) already
  rendered its fold open on a refusal, with the reason inside. The fold sits far below the first screen, so the page loaded at the top
  with nothing saying the form was refused.
- `fragments :: refusalTop` renders the same message and its *Go to the field* link in a box (`#account-refusal`) at the top of the page,
  above the balance and the first card; `account.html` calls it for the four refusals (`error`, `flowError`, `lenderError`, `termsError`).
  Only one form is posted at a time, so there is one box. No script is needed: it is plain markup, the link is an ordinary anchor to the
  field inside the open fold.
- The box inside the fold stays and keeps `role="alert"`; the box at the top has no role, so a refusal is announced once.
- Spec change to two existing assertions (hard rule 3), in `AccountsPagesTest`: they required the reason to be the first occurrence on the
  page, after the section heading; they now look for it after the heading, because it is now on the page twice. New test: all four forms.
