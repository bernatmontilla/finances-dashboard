# Planning round 9 (M11): the choices

Round 9 plans M11. The owner asked on 2026-12-12 for a full transformation of the interface and its
accessibility: the app "feels lacking and hard to understand and use". The lead looked at 23 pages
of the demo at 1366 px and 360 px, asked four questions, showed two designs and built the plan from
the answers.

## What the look at the demo found

Measured on the `full` demo scenario; the reason for each M11 issue.

| Where | What |
|---|---|
| Overview | Six red *Stale* badges for two causes; every card label is an underlined link; headings, links and figures have the same weight. |
| Menu | 17 entries and 8 more under Settings; build-ups, import, bank pages and the split review only reachable from inside another page. |
| Inbox | 24 rows of the same shape with four controls each: 129 controls, 6,600 px on a laptop. |
| Fixed costs | A row that needs a look shows up to nine actions in a narrow column. |
| Transactions | 10,800 px at 360 px. |
| Account page | 81 folded sections, 9,400 px at 360 px. |
| Wealth, Runway, Forecast | Paragraphs of method before or between the figures (Wealth: 670 words, 26 folded sections). |
| Settings | One page of 800 words and 6,000 px. |
| Forms | Help behind *?* buttons; selects for two choices; optional fields mixed with the needed ones. |

## The owner's answers

| Question | Answer |
|---|---|
| What makes it hard? | All four: no clear hierarchy, too much text and jargon, tasks take too many steps, hard to find things. |
| How deep? | Redesign structure and look. Same stack: pages rendered on the server, no new dependency, everything works without the script. |
| Accessibility target? | WCAG 2.2 AA checked for real per page, plus rules for reading effort. |
| Mockups first? | Yes, two directions to choose from. |
| Which direction? | The recommended mix (2026-12-13): the bold direction for *Today* and for categorising one at a time, tables for the long lists. |

The two directions were *Ledger* (calm, dense, menu on the left, tables) and *Signal* (bold, spacious,
one big number, one decision at a time, bar at the top). The chosen mix is written down in
`docs/product/DESIGN.md`; its pictures are in `docs/product/design/`.

## Shape

- **One milestone, M11 "clear at a glance"**. It changes where things are and how they look, never
  what a figure is. `PRODUCT.md` changes: *Look and use* is rewritten, and *Words* gains *Today*
  and *To do*.
- **Ten issues, one pull request each**, not bundles: every one changes templates and `static/`,
  which are risky paths, so each is reviewed in CI on its own and can be reverted alone.
- **The look and the menu first** (#722, #723), so every page changes colour and type in one step
  and no page issue invents its own parts. Then the pages, two at a time where their templates
  differ. The check of every page is last (#731).
- **`Parallel: 2`**: the rows share `app.css` and `fragments.html`. The first row adds every shared
  part so the later ones mostly touch their own templates.
- **The plan issue #732 has no `plan` label yet**: dispatch reads every open issue with that label,
  so the label is the owner's *go*.

## Choices the lead made (the owner said: do what is recommended)

| Choice | Why |
|---|---|
| The accent changes from teal to indigo | Part of the chosen direction; the meanings of green, red, amber and slate stay. |
| *Stale* reads *out of date* in the interface, in amber, said once with its cause | Six red badges for two causes was the loudest thing on the overview. Hard rule 9 is unchanged: every figure keeps its age, and a stale one says so in words with a sign. The word in code stays *stale*. |
| *Home* becomes *Today*, *Inbox* becomes *To do*, *Reservations* becomes *Reserved* in the menu | Plain words for what the page is for. The words in code stay. |
| Seven menu entries, a group's pages as tabs, a bar at the top on a laptop | Fewer choices at once; the tabs show the siblings where they are needed. |
| Categorising one at a time, with the list one tap away | One decision in view on a phone; the list stays for a laptop sitting and for *choose several*. |
| A page per fixed cost | Nine actions per row become a link; the list only offers answers to what needs a decision. |
| Settings becomes several pages | A page a person can take in. The old anchors lead to the new pages. |
| Dates read *22 Dec*, ages *5 days ago* | Easier to read than `2026-12-22` and *14 w*; the exact date stays available. |
| The system font stays | A bundled font file is a new thing to serve and to license for little gain; the owner can ask for one later. |
| No new dependency, no browser tests in the build | Hard rule 2. The checks by browser are the `ui-checker` and the hand check of #731. |
| No URL changes; `/fixed-costs/{id}` and the Settings pages are added | Bookmarks and notification links keep working. |

## Not in M11, stays open

Everything under *Later* in the roadmap; the acceptance checks of M3 to M10 on a running
installation. What the M11 check of every page finds and cannot fix small becomes new issues.
