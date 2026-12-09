# 512 and 513: radius and size tokens in app.css

**Issues:** #512 and #513 (part of bundle #632). No page changes: each literal became the token of exactly the same value.

- Radius: `--radius-sm` 0.25rem, `--radius-md` 0.375rem, `--radius` 0.5rem (as before), `--radius-lg` 0.75rem. The one radius written as
  `var(--space-1)` (the key caps) is `--radius-sm`. A circle (`50%`) and a pill (`999px`) stay as they are.
- Sizes: `--tap` 2.75rem (the tap target, 70 places, also inside the `calc` of the month chart), `--menu-width` 15rem (the sidebar and the
  body's left padding), `--menu-clearance` 5.5rem (the room under the phone menu, three places).
- `SizeTokenGuardTest`: no rem literal in a `border-radius`, none of the three sizes outside the token block, and each token is defined once.
  Comments may still name the numbers.
