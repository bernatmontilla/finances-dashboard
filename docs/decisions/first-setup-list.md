# The first setup list: what is left before all spending is seen

An empty installation said *Nothing needs you* and offered only *Add an account*, a form that does not mention linking a bank. And an
installation that was half set up said nothing at all: an account of a linked bank that was never added, or private purchases on the
business card that never arrive, are spending the owner does not see and is not told about. The owner approved a guided first setup.

- **Five steps, worked out on read** (`FirstSetup`, a pure rule over counts): link the banks, private purchases on the business card, own
  IBANs that are no account here, the categories of older payments (largest shops first), the fixed costs. Nothing has to be ticked.
- **Where.** On *Today* under the headline while a step asks for something, and always on `/setup` (linked from *Bank and sources*). Without
  any account Today shows every step, in place of *Needs you*, whose empty sentence would contradict it; once there is an account it shows only the
  steps that are left, after what needs the owner, so it stays short on a phone and out of the way of what is urgent.
- **It ends by itself.** The categories count as checked when four in five older transactions have been handled (the
  last ones are one-off payees), and one confirmed fixed cost is enough: a later proposal is a card of *Needs you*. Own IBANs are
  *If you have any*: only the owner knows, so that step never keeps the list open.
  It returns when there is something new to do: a linked bank offers an account that was not added, older history is imported without
  categories, a first business account is added, or the first fixed costs are found. An offered account the owner does not want is what hiding the list is for.
- **Hiding it** is one moment, `appearance.setup_hidden_at` (V69): in the backup, and in the data export as the last column of `appearance.csv`.
- **The business card step** shows only when a business account or the after-tax source is in use. Private purchases paid with the business card come from
  the bookkeeping tool (`docs/contracts/private-expenses-source.md`), which counts each of them once; without it they are missing from the
  spending and nothing said so. Marking them by hand on the business account was considered and left out: it would be a second route for the
  same purchases.
- *Add an account* now says that a bank can be linked instead.
