# 109: clip long raw text with a way to see it whole

Builds on the design pass of #78 and the row layout of #108. Display only: `finances.accounts` (`CleanText`, the stored fields) is untouched.

## What changed

- A transaction description (transactions page, account page, review inbox) and an import preview cell or header that is too long is cut off
  and opens to the whole text on tap, click or the keyboard. A `<details class="clip"><summary><span class="clip-text">…</span></summary></details>`,
  no script, in the style of the age, stale and "As delivered" pieces. The whole text is in the HTML once; there is no `title` copy of it.
- A short text keeps its old markup (`<span class="muted">`, plain `<td>`/`<th>`), so no existing assertion moved.
- Before this, descriptions were always shown in full and the preview cells were cut off by CSS with no way to read the rest.

## Choices

- **"Long" is decided in Java** (`LongText.isLong`), never in a template: more than 70 code points for a description (about two lines at 360 px),
  more than 24 for a preview cell (about 14rem). Runs of spaces collapse and the ends are stripped first, as the browser shows it; code points are
  counted, not chars. Template methods are `hasLongDescription()` (a record `isX()` next to a component `x` would confuse the template) and
  `Preview.clipped(text)`.
- **Character count, not measured width**: it can only be decided on the server without script. A wrong guess costs an opener with little hidden,
  never hidden text without an opener.
- **Closed**: a description shows two lines (`line-clamp`), a cell one line with an ellipsis. **Open**: the whole text, wrapping, in the same width.
  The marker (the same triangle as `details.age`) is a flex sibling of the text, so the clip never hides it.
- **The plain preview cell is no longer cut off.** `max-width`, `overflow` and `text-overflow` moved from `table.preview td` to `details.clip`.
  A cell of 24 code points or less shows whole.
- **A guard** (`GuardTest.textIsOnlyCutOffByTheCssOfAnOpener`): a CSS rule with `text-overflow` or `line-clamp` must have `.clip` in its selector,
  so text is only ever cut off where an opener exists.
- No new message key: the summary is the data, the marker a CSS symbol, and `<summary>` tells assistive technology open or closed.

## Not done (filed as issues)

Candidate descriptions on the reservation close page (inside a radio label, #220), notes (#221), the split page header (#222), a setting for
the limits (#223). The counterparty name stays whole (cut-off names are #113).
