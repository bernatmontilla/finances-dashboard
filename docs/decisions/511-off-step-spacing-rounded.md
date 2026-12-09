# 511: off-step spacing values rounded to the nearest step

**Status:** done. **Issue:** #511 (part of bundle #632); the owner's choice in planning round 6: round each value to the nearest step
(`plan-round-6.md`). Follows `347-spacing-steps.md`, whose table of values that stayed literal is now empty.

| Was | Now | Note |
|---|---|---|
| 0.125rem | `--space-1` (0.25) | hairline gaps and the badge ring; the smallest step |
| 0.3125rem | `--space-1` (0.25) | bottom of a phone-menu entry; the entry keeps its 2.75rem `min-height` |
| 0.375rem | `--space-2` (0.5) | a tie between 0.25 and 0.5 goes **up** |
| 0.625rem | `--space-3` (0.75) | a tie goes up, so list rows and links stay at least as tall as the 2.75rem tap target |
| 1.25rem | `--space-5` (1.5) | a tie goes up; two indents |

The look changes by at most 0.125rem per value. `SpacingGuardTest` now refuses these five literals inside a spacing property as well.
Assertions of that guard changed because the spec changes the rule: the sample that said an off-step value passes now says it fails.
Not spacing and untouched: `0.125rem`-like values in `width`, `height`, `font-size`, `border-radius`.
