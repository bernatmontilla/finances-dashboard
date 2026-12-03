# 305: light, dark or system theme switch

Issue #305 (M6). The owner picks *System*, *Light* or *Dark* in Settings. The choice applies to every page, survives a restart, a backup and a
restore, and is in the data export. It works without script.

## Decisions

- **Store.** A one-row table `appearance` (`V31__theme.sql`): `theme` is `system` (default), `light` or `dark` (a CHECK keeps it valid) and
  `changed_at` (UTC, empty until the first save). It is written only by `finances.settings.ThemeService`. It is read on every page render and
  never cached: a restore swaps the database file under the running application, so a cache would show the old theme. The read is a primary-key
  lookup on one row.
- **On the page.** Every template writes `data-theme="system|light|dark"` on `<html>` through the `@theme` bean (`ThemeChoice`), the same pattern as
  `@menu` (#303), so the error page gets it too. A failing read falls back to `system` and logs only the exception class; it never breaks a page.
  The tag is `<html th:with="themeValue=${@theme.value()}" th:data-theme="${themeValue}">`, not a bean call inside `th:attr`/`th:data-theme`: Thymeleaf 3.1 evaluates default attributes in restricted mode and refuses a bean reference there (`th:with` is not restricted, as the menu already shows). `GuardTest.everyTemplateWritesTheThemeOnItsHtmlElement` fails when a template misses it. `current()` reads only the `theme` column, so a damaged `changed_at` cannot break a page. The `color-scheme` meta of the head fragment follows the
  choice (`light dark` for system).
- **CSS.** Decision 302 left the mechanism to this issue. The light `:root` block is unchanged. The dark tokens are in two blocks with the same
  specificity: `@media (prefers-color-scheme: dark) { :root:not([data-theme="light"]) { … } }` (System on a dark device) and
  `:root[data-theme="dark"] { … }` (Dark). `:root[data-theme="light"]` only sets `color-scheme: light`. `light-dark()` was not used: it would rewrite
  every token and the guard parser.
- **Guard.** `ContrastGuardTest` now finds the light block and both dark blocks by selector instead of by position. It fails when the two dark
  blocks differ (tokens or values) and when a hex colour is outside the three blocks. Every existing contrast check still runs, on light and dark:
  nothing was loosened (hard rule 3); only how the blocks are found changed.
- **The form.** Plain HTML in a new first section of Settings: a fieldset with a legend, three labelled radios and a Save button. It posts to
  `POST /settings/theme` and redirects to `/settings?theme=saved#theme`. A missing or unknown value answers 400 with the settings page and nothing is
  stored. The same-origin filter covers the POST.
- **Export.** `appearance.csv`, the last entry, one row, columns `theme` and `changed_at`, read through `ThemeService.stored()`. The contract
  stays version 1; the first 31 entries are unchanged (backwards-compatible, as in 213 and 214).
  `DataExportTest` previously asserted that `debt_terms.csv` is the last entry; the spec adds a file after it, so that assertion now says it is the
  second to last (and the two exact entry lists in `DataExportTest` and `SettingsBackupPagesTest` got the new name).
- **Backup.** No code change: the backup is a `VACUUM INTO` copy of the whole database, so the row travels with it. A backup of database
  version 30 or older restores, is migrated, and gets `system`.

## Not done (filed separately)

Adding `finances/settings/**` to the `risk:high` globs (#366), a one-tap toggle in the menu (#367), a per-device cookie (#368).
