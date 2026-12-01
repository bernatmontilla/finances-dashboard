# 302: colours and design tokens

First row of the M6 look lane. All of it is in `static/app.css`, one helper (`CategoryColour`) and two tests; no template changed.

## Tokens

Every colour is a `#rrggbb` value in the two `:root` blocks (light, then the `prefers-color-scheme: dark` one) and nowhere else in the
file. Every colour token is redefined in the dark block. `ContrastGuardTest` reads both blocks.

| Token | Means | Light | Dark |
|---|---|---|---|
| `--bg` | page background | `#f4f6f8` | `#0f172a` |
| `--surface` | card, field | `#ffffff` | `#1e293b` |
| `--text` / `--muted` | text / secondary text | `#1b2430` / `#566170` | `#e2e8f0` / `#a3b0c2` |
| `--line` | soft, decorative border (not checked) | `#d9dee4` | `#334155` |
| `--control-line` | border of an input, select, textarea (3:1, WCAG 1.4.11) | `#7b8794` | `#7c8aa0` |
| `--accent`, `--accent-fg` | actions, links, current menu item; text on it | `#0f766e`, `#ffffff` | `#5eead4`, `#0b1220` |
| `--in` | money in, on track (green) | `#15803d` | `#4ade80` |
| `--over`, `--over-bg`, `--over-fg` | over, below zero, stale, an error (red); its tint; text on a filled red button | `#b42318`, `#fdecea`, `#ffffff` | `#fca5a5`, `#3b1d1d`, `#3b0a0a` |
| `--attention` | needs attention (amber) | `#92400e` | `#fbbf24` |
| `--planned` | reserved, planned (slate); no class uses it yet, the later rows do | `#475569` | `#a5b4c8` |
| `--cat-1` … `--cat-8` | category colours | see `app.css` | see `app.css` |

Also: `--space-1` … `--space-6` (0.25, 0.5, 0.75, 1, 1.5, 2 rem), `--radius` (0.5 rem), `--card-padding` (`--space-3`) and a `.card` rule.
The old `--fg`, `--danger`, `--danger-bg`, `--owed`, `--incoming` are gone (`--fg` is `--text`, `--danger` is `--over`, `--owed` is `--attention`,
`--incoming` is `--in`).

## Class to token

- Green (`--in`): `.amount.incoming`, `.transactions li.incoming` (edge rule), `.bar-income`, `.legend-income`.
- Red (`--over`, `--over-bg`): `.error`, `.headline:has(.negative)`, `.headline-amount.negative`, `.buildup-total .negative`, `.headline-negative`,
  `details.stale summary`, `.goal-mark`, `.budget-state.over`; `button.danger` is filled `--over` with `--over-fg` text.
- Amber (`--attention`): `.notice.warning`, `.budget-state.near`, `.amount.owed`, `.line-chart.owed path`.
- Accent (`--accent`): links, buttons, focus outlines, the current menu item, `.bar-spent`, `.legend-spent`, `.line-chart path`.
- `.headline`, `.offer`, `.notice`, `.line-chart svg` and the new `.card` use `--surface`, `--line` and `--radius`.
- Every coloured place keeps the word or sign it had (stale mark, "Below zero" with a warning sign, the budget state word, "owed", the edge of an incoming row).

## Differences worth knowing

- `.notice.warning` and `.budget-state.near` were red or brown before; they are amber now, because red is kept for over, below zero, stale and errors.
- `.amount.owed` and the debt line are amber (the figure already says "owed"; red would make every loan look like an alarm).
- `.goal-mark` is red for both of its texts (under water, past date); splitting it needs a template change and is its own issue.
- Fields get `--control-line` (3:1) instead of the soft `--line`.
- The dark block is the only dark rule. The theme switch in Settings (a later issue) may add a selector-based one; that issue extends the guard.

## Category colour

`CategoryColour.slot(id)` is `floorMod(id - 1, 8) + 1`, and `cssClass(id)` is `"cat-" + slot`. The colour follows the id, so renaming, archiving
or adding a category never changes it. Categories 9 and up share colours with 1 to 8, so a colour alone never identifies a category: a chart
always has the name beside it. `.cat-N` sets `--cat`, so a chart uses `fill: var(--cat)` or `color: var(--cat)`. Nothing calls the helper yet.

## The guard

`ContrastGuardTest` computes WCAG 2.2 contrast in plain Java. 4.5:1: `--text`, `--muted`, `--accent`, `--in`, `--over`, `--attention`, `--planned` on
`--bg` and on `--surface`; `--accent-fg` on `--accent`; `--over-fg` on `--over`; `--over` and `--text` on `--over-bg`. 3:1: `--control-line` and
`--accent` on `--bg` and `--surface`; each `--cat-N` on `--surface`. It also fails when a colour token is missing or not `#rrggbb` in either block,
when the eight category colours of a mode are not distinct, when a hex colour appears outside the token blocks, or when an old token name returns.
