# Design

How the rules of *Look and use* in [PRODUCT.md](PRODUCT.md) look. Chosen by the owner in planning
round 9 from two directions (`docs/decisions/plan-round-9.md`). Built in M11.

The pictures are in [design/](design/): `today.html`, `to-do.html`, `transactions.html`,
`fixed-costs.html`, `form.html`. Open one in a browser; narrow the window for the phone layout, and
it follows the system's light or dark. They hold fictional data only. They are pictures, **not code
to copy**: the real pages are Thymeleaf templates with every text in `messages.properties`, styles
only in `app.css`, no inline style or script, and they must work in every browser the app supports
without container queries. Where a picture and this page disagree, this page wins; where this page
is silent, the picture decides.

## What it should feel like

One big number, then what needs you, then the rest. Bold and spacious on the pages you glance at
(*Today*, *To do*, a Plan page's top); calm and dense where you scan many rows (transactions,
accounts, reviews). A page never explains itself in a paragraph before it shows anything.

## Tokens

All colours stay tokens in `app.css` (light, device dark and chosen dark, as today), all checked by
`ContrastGuardTest`. The values in the pictures are the starting point; a value that fails the guard
is changed, the guard is not.

| Token | Light | Dark | Used for |
|---|---|---|---|
| background | `#f1f2f7` | `#0c0e1d` | the page |
| surface | `#ffffff` | `#181b33` | cards, fields, the bars |
| text | `#14162e` | `#e8e9f6` | text |
| muted | `#565a75` | `#a9adc9` | secondary text, ages |
| line | `#dfe1ec` | `#2e3256` | card borders, row lines |
| control line | `#7d819c` | `#7f84a8` | borders of fields and quiet buttons (3:1) |
| accent | `#4338ca` | `#a5b4fc` | actions, links, the current menu item |
| soft | `#e8e9f6` | `#23274a` | current menu item background, date tiles, hints |
| headline | `#191b45` | `#262a63` | the headline block on *Today*, with white text |
| in, over, attention, planned | as today | as today | money in or on track; over or below zero; needs attention or out of date; reserved or planned |
| category 1 to 8 | as today | as today | charts |

- **Type**: the system font. Base 17 px on the glance pages, 15 px inside tables. Page title 34 px
  (28 px on a phone), section title 21 px, both bold with slightly tight letter spacing. The headline
  number 68 px (48 px on a phone); a card's key number 40 to 48 px. Amounts use tabular figures and
  never wrap. Sizes are tokens (`SizeTokenGuardTest`).
- **Shape and space**: cards with a 20 px radius and 24 px padding (18 px on a phone); fields and
  buttons with a 12 px radius; 20 to 24 px between cards. Spacing stays on the step tokens
  (`SpacingGuardTest`).
- **Amounts**: `€1,234.56`; money in is `+ €12.50` in green, money out `− €43.21` in the text colour
  (the sign carries it, not red); a debt reads *owes €15,000.00*.
- **Dates and ages**: *22 Dec*, *22 Dec 2027* when not this year, *5 January 2027* in a sentence or a
  field. Ages: *today*, *yesterday*, *5 days ago*, *14 weeks ago*. The exact date and time stay
  available (a `title` and the *Details*). One formatter in the domain or web layer, unit tested;
  no template formats a date itself.

## Parts

Each exists once, as a fragment or a class, and pages use it instead of their own markup.

- **Button**: filled (accent) for the one main action of a page or card; outlined for the other
  answers to the same question; quiet (surface with a control line) for everything else. At least
  48 px high. A destructive answer is outlined in red with its word, and asks before it acts.
- **Top bar and bottom bar**: see *Layout* in `PRODUCT.md`. The current entry has the soft
  background and the accent colour and `aria-current`. *To do* shows its count.
- **Tabs**: pills in one row that scrolls sideways on a phone; the current one is filled. Used for a
  menu group's pages (Plan, Wealth, Reports, Settings) and for the parts of *To do*. They are links,
  not a script widget.
- **Headline block**: only on *Today*. The scope switch (Private, Business), *Free to spend* with
  the number, one sentence that says what it is made of, its age, and the link to the build-up.
  Beside it (below it on a phone) up to three more figures, each with its own age line.
- **Decision card**: a card with an amber border, a small label with a sign (*missing*, *price
  changed*), the name, one sentence saying what happened, and two or three buttons that answer it.
- **Need card**: on *Today*: a large count or duration, what it is, one button. At most three; the
  rest is one line of links (*Also waiting: …*).
- **Row with a date tile**: for things that happen on a day (fixed costs still to come): a square
  tile with day and month, the name with one muted line under it, the amount, an arrow when the row
  opens a page. A paid row shows a green check in place of the tile, and the word *paid*.
- **Table**: for long lists. Muted small column heads, 15 px rows, amount right-aligned, the name as
  the link. Below 700 px each row becomes a block: name and amount on the first line, the rest
  under it. Never a horizontal scroll.
- **Tag**: a pill with a border for a category or a state; with a sign when it warns (*no category*).
- **Progress bar**: 10 px, rounded; the words next to it carry the numbers (*€41.82 left*, *€374.18
  of €416.00*).
- **Field**: label above, the field at least 44 px high, a hint sentence under it, the error under
  it in red with a sign and named in the box at the top (as built in M9). Two to four choices are
  radio buttons drawn as boxes, not a select. Optional fields that few need fold behind one
  *Details* line that says what they are for.
- **Age line**: muted small text by its figure; when stale an amber ⚠ beside it, with the words *out of
  date* for a screen reader; it opens the reason. Hard rule 9 holds on every figure, also the small ones in the headline block.

## Page patterns

- **Today** (`design/today.html`): *Spent this month* (the largest number of the page, with the
  largest categories); headline block; *Some figures are out of date* (each cause once, with its
  fix, only when there is one); *N things need you* (need cards); *Still to come*;
  *Budgets*; *Reserved*; *Accounts*. *Yours in total* is the third state of the scope switch or a
  line in the build-up, whichever the spec finds simpler; it is not lost.
- **To do** (`design/to-do.html`): tabs *Categorise*, *Transfers*, *Fixed costs*, *Income*, each
  with its count; a tab with nothing waiting says so in one line. *Categorise* shows one
  transaction at a time: where and when, who, what, the amount; the suggestion as the filled button;
  the owner's most used categories as buttons and *All categories…* for the rest; *It is a transfer*,
  *Split it*, *Skip for now*. Each answer is a form post that comes back with the next transaction,
  so it works without the script; the script adds the keys. *See all as a list* is the table of the
  same rows with a category field per row and *choose several*, for a laptop sitting. A group of
  rows that look like one thing (one counterparty, own accounts) is offered once, above. *Filed
  automatically* lists the newest payments filed without asking, below, each with two other categories and
  *Another…*: folded while something waits, open when nothing does.
- **A list page** (`design/transactions.html`): title, the filters in one card (the three most used
  shown, the rest behind *More filters*), one line that says how many rows and how old, the table.
- **A Plan page** (`design/fixed-costs.html`): title and the one add button, the group's tabs, a
  summary card with the key number, *N need a decision* (decision cards), then the rows grouped by
  what the owner asks (*Still to come*, *Paid*). A row opens its own page, which holds its history
  and every action; the list offers none besides the decision cards.
- **A form** (`design/form.html`): a back link, the title, one card at reading width, the fields in
  the order a person would say them, *Save* filled and *Cancel* quiet. A confirm page is the same
  with the consequence in one sentence and the two answers.
- **A report or wealth page**: the key figure or chart first, then cards with one subject each; an
  explanation is at most two sentences, the rest folds behind *Details*.

## Easy to read (checked by hand before a page's change merges)

1. One filled button per page or card.
2. Nothing warns twice for one cause on one page.
3. No paragraph above the first figure; no card with more than two sentences outside *Details*.
4. At most seven choices of equal weight in view; more are grouped or folded.
5. The same thing is in the same place and has the same name on every page.
6. A product word (*scope*, *reservation*, *runway*, *build-up*) is explained in one sentence the
   first time a page uses it, or not used.

## Accessible (checked per page; a guard test where files can tell)

Keyboard: every control reached in reading order, focus always visible (a 3 px ring in the accent
with 3:1 against what is around it), a skip link, no trap. Screen reader: one `h1`, headings in
order, landmarks, every control and every chart named, a count change in *To do* announced, an error
tied to its field. Sight: AA contrast in light and dark, 200% text without loss, reflow at 320 px,
nothing told by colour alone. Touch: targets of 44 px with room between them. Motion: none unless
asked for, and never when the system says reduce.
