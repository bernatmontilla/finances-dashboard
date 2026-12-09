# 589: the hint of a private expense is pre-filled in an offered rule

Follow-up of #171 (decision `171-rule-category-hint.md`, *Left out*). Part of bundle #640. Release: minor.

## What changed

The rule offered after a hand choice (`RuleOffer`, from the review inbox, the history clean-up or a
transaction's page) carries the `category_hint` of the row it comes from, when the row is a private
expense from the bookkeeping tool that has one. The offer form then shows one more field, *Category hint
of the bookkeeping tool is*, filled in; the owner can change or empty it before saving, and "count again"
counts with it.

## Decisions

- **The hint narrows the rule, and the owner can see and clear it.** A rule on a counterparty with the hint
  of the row it came from catches only rows with that same hint (equality, decision 171). That is the
  recommended option of planning round 6; the field is visible so a wider rule is one clear away.
- **Only a usable hint is offered.** A blank hint, or one longer than `CategoryService.MAX_TEXT_LENGTH`
  (a rule would refuse it), is left out. The hint is offered as the tool wrote it; the rule stores it
  folded, as before.
- **A hint is never the only condition.** An offer always has a counterparty or an IBAN, so the V15 CHECK
  and `NO_MATCH_FIELD` are untouched.
- **The field is shown only when there is a hint** (`OfferView.hasHint()`): rows of banks, CSV and by hand
  have none, so their offer is unchanged. After the owner empties the field and counts again, the field is
  no longer shown for that form; the page offer starts again with the hint.
- No new column, no migration, no new setting; the messages are English only (`offer.hint.hint`).
- No hint text is logged (hard rule 11).

## Backwards compatibility (hard rule 4)

`RuleOffer` keeps its four-argument constructor and `of(...)`; the posts of `/review/rule` and
`/history-cleanup/rule` take an optional `hint`, so an older form still saves the same rule.
