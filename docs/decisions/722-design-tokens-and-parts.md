# 722: the new look in one place (M11)

Issue #722, first row of M11 (`docs/decisions/plan-round-9.md`, `docs/product/DESIGN.md`). Every page takes the new
colours and type at once, in its old layout; the later page issues only arrange the parts below.

## Tokens

- The names stay (`--bg`, `--surface`, `--text`, `--muted`, `--line`, `--control-line`, `--accent`, `--accent-fg`) and take
  the values of DESIGN.md. New: `--soft`, `--headline`, `--headline-fg`. The two dark blocks stay identical.
- **One value differs from "as today"**: light `--in` is `#147a38` (was `#15803d`). The old green was 4.49:1 on the new
  light background `#f1f2f7`, just under 4.5:1; the guard is not changed, the value is. Every other DESIGN.md value passes
  as written, light and dark. Dark `--headline-fg` is white on `#262a63`.
- `ContrastGuardTest` grows (nothing removed): `text`, `muted`, `accent` on `soft` at 4.5:1; `accent` and `control-line` on
  `soft` and `headline-fg` on `headline` at 3:1 (the focus rings); `headline-fg` on `headline` at 4.5:1.
  `theTwoDarkBlocksMustHoldTheSameTokensAndValues` used a literal `#0f172a`; it now reads the real dark `--bg` and changes
  it, so it follows the token. It checks the same thing as before.
- Type tokens (light block): `--text-base` 17 px, `--text-table` 15 px, `--title` 34 px, `--title-phone` 28 px,
  `--section` 21 px, `--headline-size` 68 px, `--headline-size-phone` 48 px, `--key-size` 40 px. `SizeTokenGuardTest` refuses
  these values as a literal `font-size` outside the token block. The transaction page's amount (`1.75rem`) now uses
  `--key-size`, because `1.75rem` is the phone page title.
- Shape: `--radius-card` 20 px, `--radius-control` 12 px, `--card-padding` 24 px (18 px below 64rem, set in a media query),
  `--button-height` 48 px. Cards gap and the old radius tokens stay.

## Parts (classes; the demo's parts page, `/demo/parts`, shows each)

| Part | Class |
|---|---|
| Buttons | `button` / `.button` quiet; `.filled`, `.outlined` (`.secondary` is the older name), `.destructive`; `button.danger` stays for the filled red |
| Card | `.card` |
| Tabs | `.tabs` on a `div` with `role="group"` (not a `nav`: a page has one `nav`, `PageStructure`), current link `aria-current="page"` |
| Decision card | `.decision-card` with `.decision-label`, `.decision-name`, `.decision-sentence` |
| Need card | `.need-card` with `.need-count`, `.need-what` |
| Row with a date tile | `.date-rows` > `.date-row` with `.date-tile` (`.tile-day`, `.tile-month`) or `.date-paid`, `.date-row-body`, `.arrow` |
| Table | `.table` (`.col-name`, `.col-amount`); blocks below 700 px |
| Tag | `.tag`, `.tag.warn` |
| Progress bar | `.progress` around a `progress` element and `.progress-words` |
| Field | `.field` with `.field-hint` and `.field-error`; `fieldset.choices` with `label.choice-box` (not `.choices` alone: `ul.choices` already exists) |
| Age line | the fragment `ageBadge`, restyled as quiet text, still a `details` |
| Headline block | `.headline-block` with `.headline-number`, `.headline-sentence`; the overview keeps the old `.headline` until the Today issue |

## Wording, ages, dates, amounts

- The interface says *out of date*, never *stale*: eight message values changed, including two notification texts. Keys,
  classes and `PRODUCT.md` keep *stale*. `DesignGuardTest` fails on any message value that says *stale*. The stale mark is
  amber (`--attention`) instead of red; `.yours-total-stale` too.
- Ages read *today*, *yesterday*, *5 days ago*, *2 weeks ago* (`age.short.*`).
- `DateText` (`shortDate`, `longDate`, `moment`) and `AmountText.signed` are pure and unit tested. #722 uses `longDate` for the
  date in `BalanceView`, `DeliveryView` and the private-expenses `AgeView`, so the age line reads *as of 22 December 2026*;
  the balance history table shows the same long date. Every other date and amount moves to them in the page issues
  (follow-ups #736 and #737 hold what was left out). `Money.format()` is unchanged.
- `balance.owed` reads `owes {0}` (lower case, as DESIGN.md).

## Not in the jar

The parts page is `src/test/resources/templates/parts.html`, served by `finances.dev.DemoPartsPage`, which the demo
registers as a source of its own (a `@RequestMapping` class, no stereotype, so no test's component scan finds it).
`DesignGuardTest` fails when anything in `src/main` refers to it. Its texts sit in `messages.properties` under `parts.`
(a guard test needs every text there); they are a few unused keys in the jar.

## Tests that changed on purpose (hard rule 3)

Listed in the pull request: expected texts that follow the spec (`3 d` to `3 days ago`, `Stale` to `out of date`,
`Owes` to `owes`, ISO dates in age lines to long dates).
