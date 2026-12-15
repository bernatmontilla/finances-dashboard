# 731: accessibility guards (first slice of the M11 accessibility and reading check)

Issue #731 as written (walk every page of the demo by hand in four scenarios, two widths and two themes,
plus eight guards and the fixes) is more than one pull request can hold. This one builds the guards and the
fixes they force. The hand walk is #839 and the update of `docs/product/CURRENT.md` is #840.

## Which guard holds which rule

Rules are the ones of *Accessible* and *Easy to read* in `docs/product/DESIGN.md`.

| Rule | Held by | Seeded failing example |
|---|---|---|
| One `h1`, headings in order, landmarks | `PageStructure.problems`, run by `DemoDataTest.everyPageHasOneHeadingTheLandmarksInOrderAndNoSkippedHeadingLevel` on every GET page of the full demo, and on `/` of `empty`, `negative` and `stale` (`DemoScenarioTest`) | `PageStructureTest.itRefusesTwoOrNoHeadingOneAndASkippedLevel` (already there) |
| Every link, button and summary has a name | `PageStructure.unnamedControls` (new, same walk) | `PageStructureTest.itRefusesALinkAButtonAndASummaryWithoutAName` |
| Every field has a label | `AccessibilityGuardTest.everyFieldOfEveryTemplateHasALabel` (already there) | `theLabelGuardRefusesWhatItIsMeantToRefuse` |
| Every chart has a name, every svg a text alternative | `AccessibilityGuardTest.everyLineChartHasAName` (the list of pages without a name is gone), `PageStructure` (svg), `DemoDataTest.everyLineChartOfTheDemoIsAFigureWithAName`, and the build-up page tests in `HeadlinePagesTest` | `theChartGuardRefusesWhatItIsMeantToRefuse` |
| One filled button per card | `PageStructure.cardsWithSeveralFilledButtons` (new, same walk) | `PageStructureTest.itRefusesACardWithTwoFilledButtons` |
| No page text set in a template | `GuardTest.noTemplateHoldsAUserVisibleTextLiteral`, now on the method `textLiterals` | `GuardTest.aTextLiteralInATemplateIsFound` (new) |
| Skip link, shell, footer outside `main` | `AccessibilityGuardTest` (already there) | `theShellGuardRefusesWhatItIsMeantToRefuse` |
| Every menu page has the tabs of its group | `NavigationGuardTest` (already there) | its own seeded tests |
| Focus ring 3 px | `DesignGuardTest.everyFocusRingIsThreePixels` (already there) | `aThinnerFocusRingIsFound` |
| No rule switches the ring off | `DesignGuardTest.noRuleSwitchesAFocusRingOff` (new) | `aFocusRingSwitchedOffIsFoundExceptOnATabindexMinusOneTarget` |
| Every element a template makes focusable has a ring | `DesignGuardTest.everyElementATemplateMakesFocusableHasARing` (new) | `aFocusableElementWithoutARingIsFound` |
| No motion outside the reduced-motion block | `DesignGuardTest.motionIsOnlyWrittenForPeopleWhoDidNotAskForLess`, now on the method `motionOutsideTheReducedBlock` | `motionOutsideTheReducedBlockIsFound` (new) |
| Targets of 44 px (the tap token on every control class) | `SizeTokenGuardTest.everyControlOfTheStylesheetHasTheTapTargetNotALiteral` (new) | `aTapTargetThatIsALiteralOrZeroIsFoundAndNamed` |
| AA contrast | `ContrastGuardTest` (not touched) | its own |
| Easy to read 1 (one filled button per **card**) | the card guard above | |
| Easy to read 1 (per **page**, outside a card), 2, 3, 4, 5, 6 | hand check, #839: a file cannot tell what counts as the same cause, a sentence, a choice of equal weight or the same place | |
| Keyboard order, no trap, 200% text, 320 px, reduced motion in a browser, colour alone, a count change announced, an error tied to its field | hand check, #839 | |

## What the new guards decide

- **A name** for `a` (with an `href`), `button` and `summary` in a rendered page: an `aria-label` that is not empty, an
  `aria-labelledby`, or text with a letter or a digit once what is `aria-hidden="true"` is left out. A sign alone (`×`, `→`, `?`) is not a name.
  The check reads the rendered page, not the template, because a `th:each` in a card renders many controls.
- **One filled button per card**: inside every element that has the class token `card`, at most one element has the token `filled`. A card
  inside a card is counted on its own. A page with no card has no page-wide rule here (hand check).
- **Tap target**: a `min-height` or `min-width` of a control (a rule whose last compound selector is `a`, `button`, `summary`, `input`,
  `select`, `textarea` or `label`, or has a class `button` or one that ends in `link`) is `var(--tap)`, `var(--button-height)` or a
  `calc` of them, never a literal. `min-width: 0` is the flex and grid idiom that lets a cell shrink, so it is free; it never makes a
  target smaller than its content. `min-height: 0` on a control is allowed only for the selectors below.
- **Focus**: no rule with `:focus`, `:focus-visible` or `:focus-within` in its selector has `outline: none` or `outline: 0`, except
  the targets that a template makes `tabindex="-1"` (a heading or card that focus is moved to, which shows no ring of its own):
  `.card.one`, `.one-who` and `section#current`. A test checks that `review-one.html` still has each of them as `tabindex="-1"`.
  Every element with `tabindex="0"` that is not an `a`, `button`, `summary`, `input`, `select` or `textarea` (the base rules give those the
  ring) has a `:focus-visible` rule for its tag or one of its classes. Today that is the row of the review table.

## Allowlists, each with its reason

`SizeTokenGuardTest.ZERO_HEIGHT` (`min-height: 0`):
- `button.link`: a button that looks like a link inside a line of text (WCAG 2.5.8 inline exception).
- `.skip-link:not(:focus)`: a 1 px box until it has focus; with focus it is `var(--tap)` high.
- `.advances-table td a`, `.table.transactions-table th.sortable a`, `.table.transactions-table td a:not(.tag)`: links in dense table
  rows from the tablet width up, where the row padding spaces the targets (WCAG 2.5.8 spacing). **These three are the owner's to accept**: they were
  there before this issue, from the layouts of the M11 pages, and making them `var(--tap)` would change the row height of the dense tables, which
  this issue does not do. They are listed so that the guard passes on today's file; the hand walk (#839) looks at them first, and a taller row is a
  change of those pages' look that the owner asks for there.

`SizeTokenGuardTest.WIDE_LITERAL` (a literal that is no tap size):
- `.field select`: `min-width: 12rem`, a width for the text, far above the tap size.

`DesignGuardTest.RING_OFF_TARGETS`: the three `tabindex="-1"` targets above.

## Pages the walk of the full demo does not reach

`DemoDataTest.pagesToWalk()` now holds every page that answers a GET in the full demo, except these, which need state the demo does not have:

- `/settings`: it only redirects to its first tab.
- `/health`: not a page.
- `/settings/backup/restore/{token}`: needs the token of an uploaded backup.
- `/accounts/{id}/import/preview` and `/accounts/{id}/import/confirm`: need the session of an upload in progress.
- `/settings/bank/callback`: needs the state of a link attempt in progress.
- `/reservations/{id}/link`: needs a closed reservation; the demo has none.
- `/accounts/{id}/clear-choices`: shown only when a scope change would block on category choices; the demo has none.

The ids come from the demo's tables, or from a link on a page that is already walked, so a page that stops being reachable fails the test
instead of dropping out of the walk.

## What the guards found

- `build-up.html` (three charts, four with the second history) and `forecast.html` had charts with no name. They use `namedLineChart` with
  new message keys: `buildup.afterTax.chart.name`, `buildup.afterTax.grossChart.name`, `buildup.availableHistory.chart.name`,
  `buildup.privateHistory.chart.name`, `forecast.chart.name`. The plain `lineChart` fragment is gone. No figure, route or anchor changed.
- `app.css`: `.yours-total-fold > summary { min-height: 44px }` is now `var(--tap)` (the same size).
- Everything else the new rendered checks look for (a name on every control, one filled button per card) already holds on all the pages of the demo.

## Assertions

No existing assertion was changed or loosened. Removing `UNNAMED_CHARTS` and exempting no page from the chart guard tightens it; the one
seeded example that said "listed pages pass" now says the opposite. `HeadlinePagesTest` gained `aria-label` assertions on the build-up charts.
