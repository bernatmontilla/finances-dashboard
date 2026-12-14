# 724: Today, one headline number and what needs me (M11)

Issue #724. `/` becomes *Today*: the headline block, *N things need you*, *Still to come*, *Budgets*, *Reserved*, *Accounts*. The same services and the
same calculations; no figure changes. The build-up pages, the accounts page and `/review` are untouched.

## What it is

- **The order of urgency is a domain rule.** `finances.sync.Needs` has the `Kind` enum (the declaration order is the order), `Need(kind, count, ref)` and
  `ordered(...)`: by kind, `CONSENT_ENDS` with the fewest days first, ties by `ref` (none first); a count kind with a count of 0 or less is dropped.
  `ref` tells needs of one kind apart: a consent's id, or `Needs.AFTER_TAX`, `PRIVATE_EXPENSES`, `BUSINESS_FIXED_COSTS` for a changed source (so the
  sources come in that order). `NeedsTest` has no web layer.
- **`TodayViews` only maps.** Each kind has a factory that returns the need and the `Item` that shows it (an id, a sentence key with up to three arguments,
  the large text, the button). `TodayViews.of` calls `Needs.ordered`, makes the first three cards and the rest links. `N` counts needs (a consent each,
  a queue once).
- **Scope switch = three links.** `/`, `/?scope=business`, `/?scope=total`; `HeadlineViews.scopeOf` turns anything else into Private, never an error.
  `aria-current="true"` marks the current one. *Yours in total* is the third state, so the build-up page stays as it is.
- **Headline block.** `HeadlineViews.Block` holds the selected scope's figure, its sentence key (`today.made.*`), its age, whether it is out of date and
  the build-up links, and the three small figures: *Still to come this month* (the selected scope's `FixedCostViews.Coming`, not for the total, so no new
  sum), *Net worth* and *Runway*, each with its own age line. A figure that is not shown keeps its reason sentence and links.
- **Out of date on Today.** The headline, net worth and runway show only the `stale.mark` words with the sign (`.out-of-date`). Their cause is a need
  (`attention`, `stale-after-tax`) and so is said once. Fixed costs, budgets and the business list keep the `stale` fragment with its reason, because
  their cause may be an archived account that no need names (hard rule 9).
- **Cards.** A count kind shows the count as the large text with the existing `overview.*` sentence (so the page tests that read those sentences keep
  working); `CONSENT_ENDS` shows the days; `FORECAST_*` the lowest amount with `forecastAge`; the rest one short word (`today.word.*`). A warning card has
  an amber border, the sign and the word. The first card's button is `.filled`, the others `.outlined`. Renew stays a POST form; in the line of links a
  consent leads to `/settings/bank/consents/{id}`. A single stale account leads to its page, several to `/accounts` (the cards list every account).
- **Ids kept** as the spec lists, on the card or on the link. `wealth-card` is gone (net worth is in the block); the old `reservations` part of
  `still-to-come` is its own card `reserved-card`, rows keep `overview-reservation-{id}`.
- **Still to come**: per group the total and at most five `.date-row` (`FixedCostViews.TODAY_ROWS`), the day and month of the tile through
  `DateText.tileDay`/`tileMonth` (computed from the `LocalDate`, `Row.tileDay`/`tileMonth`), `And N more`, the *All fixed costs* link in the header. An
  overdue row has the sign and `fixedcosts.overdue` in place of the tile. The bookkeeping tool's costs stay a group of their own with `sourceAge`, `stale`
  and `businessfixedcosts.counted`, and are never in a headline. `overview.fixedCostsNote` is one muted sentence.
- **Budgets**: `BudgetViews.today`: at most three, over first, then near, then the rest in the page's order. **Reserved**: per scope the total and the
  next three due with `.progress`. **Accounts**: compact rows (name as link, kind, `balance` fragment with its age, the `stale` fragment); *Sync now* is a
  quiet button in the header when `canSync`; with no accounts, *Add an account* is a filled button.
- **Negative number**: `.negative`, the minus sign in the amount, `headline.negative`; the colour is the new token `--headline-over` (`#fca5a5`, 4.5:1
  on `--headline` in light and dark; the two dark blocks hold the same value). `ContrastGuardTest` gets the token and one pair; nothing is loosened.

## After the first review (measured with Playwright, 360x740 and 1280x800)

- **The small figures follow what needs you in the page.** The DOM order is: headline block (switch, number, sentence, age, build-up link), *N things need
  you*, then the small figures (`headlineSide`, a `role="group"`), then the other cards. On a phone this puts the number, the heading and the first need card
  in the first screen (the small figures between them took about 300 px); from 64rem the wrapper `.today-top` is a grid whose block spans both columns and
  keeps 40% of its width free, and the figures sit in that column on the block, so the laptop looks as in the picture. The cost: on a laptop the keyboard
  reaches the small figures after the need cards, not before. The spec's order inside the block (switch, number, sentence, age, link) is kept; only the
  figures moved out of the block's markup.
- **Phone fold, Private** (fold of 740 minus the 45 px bottom bar, so about 695): full: number 168-219, heading 356, first card 390-634; negative: heading 385,
  card 419-663; stale: heading 392, card 426-670; empty has no card, the page is 1112 px. The scope switch is one row of 52 px.
- **Laptop height at 1280x800**: full 2024 px (was 2931), negative 2240, stale 2123, empty 800 (it fits the screen). About 1200 is not reached: the page keeps
  7 needs (3 cards of about 300 px and a line of links), two groups of fixed costs (own and the bookkeeping tool's) with up to five rows each, three budgets,
  two scopes of reservations and six accounts. Three columns from 80rem (Still to come | Budgets and Reserved | Accounts) already put the lower cards side by side;
  the tallest column is about 990 px. Going lower means dropping content the spec keeps.
- **Budget rows keep the category colour (decision 417).** The `.progress` part of the Today budgets takes `--cat` from the `li` (`RowView.colourClass`, with
  `near`/`over` on the `li`, as in #417); there is no amber or red fill, the state is the words. `OverviewPagesTest` has the colour-class test for the `.progress`
  rows again and the stylesheet guard covers `.progress` in the budgets card as well. Reserved keeps `.progress.reserved` (planned).
- **A stale source past the third need keeps its reason** (hard rule 9): the link in *Also waiting* is followed by the `stale` fragment of the need.
- **Headline text colours** are the block's own: `.headline-title` was `--muted` (2.4:1 in light) and is now `--headline-fg`; `ContrastGuardTest` has a test that
  every colour set inside `.headline-block`, `.headline-side` and `.scope-switch` is `inherit` or one of the block's tokens. All the text of the block and the
  figures measured at 4.5:1 or more in light and dark.
- **`TodayViews.of` keeps a list** sorted by `Needs.orderedBy`, so two equal needs never merge.
- **Business has no *Still to come* figure on `full`, and that is right**: the figure is the selected scope's `FixedCostViews.Coming`, and the demo has no fixed cost
  of its own for Business (the bookkeeping tool's costs are listed in the *Still to come* card and are never counted in a headline or a figure).
- Unused after this change and removed: `overview.budgets.row`, `overview.stillToCome.none`, `overview.fixedCostsNote.name`, `overview.wealthCard`,
  `overview.wealth.all` (no guard flags unused keys; `overview.title` was unused before and stays).

## Assumptions

- The count sits twice on a count card (the large number and the existing sentence "24 transactions to categorise"). The spec says to reuse the
  `overview.*` sentences; new sentences without the count are a small follow-up if the owner prefers.
- The link in the line of links for the kinds whose old sentence is long or ends in a colon (consents, stale accounts, the notification channel) has a
  short `today.also.*` text.
- Net worth is not shown with no account in use (the headline and the Accounts card already say so and offer *Add an account*).
- The forecast card shows the whole `forecastAge` fragment, as the spec says; its list of stale parts can repeat the stale accounts' names when both
  apply. Trimming it is a follow-up.

## Page tests changed on purpose (hard rule 3)

Listed in the pull request: they read `/` for markup that moved (the h1, the folded *Yours in total*, `details.headline-stale`, the old needs list and
the wealth card). Their texts and ids are kept where the spec keeps them.
