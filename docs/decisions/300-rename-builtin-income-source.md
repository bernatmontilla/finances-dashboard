# 300: renaming the built-in income source "Paid by the business"

## What and why

The built-in income source (#296) is kept by the dashboard, so its name was fixed. That name is shown on the income page, in both reviews, the forecast
and the data export, and the default may not suit the owner. The name can now be changed; nothing else about the source can. This follows #174, which did
the same for the private-expenses account.

## Decisions

- **Its own method and its own page**, not a relaxed `update`: `IncomeService.renameBuiltIn(id, name)` writes only `name` and `changed_at`, only for the row
  with a `builtin` marker, and refuses an ordinary source with `NOT_BUILT_IN` and an unknown id with `NOT_FOUND`. `update`, `link` and `pause` still refuse
  the source (`BUILT_IN`), so kind, payer and links cannot change, whatever a form posts.
- **Page**: `GET`/`POST /income/{id}/rename`, a form with the name field only (`income-rename.html`), a *Rename* link in the built-in row's menu on the income
  page. `GET /income/{id}/edit` of the source still redirects to `/income`. For an ordinary source the rename URL redirects to its edit form. A refused
  rename shows the form again, filled in, with status 400; a successful one redirects to `/income`.
- **The name is cleaned like any source's** (`IncomeService.cleanName`, shared with `validate`: trimmed, not empty, at most 100 characters). Names are not
  unique anywhere in the app.
- **Nothing depends on the default name**: the source is found by `builtin` / `IncomeSource.builtIn()`, never by name. `ensureBusinessPaidSource()` inserts only
  when no built-in row exists, so a later private-expenses fetch never resets the name. `BUSINESS_PAID_NAME` is only the name of a newly created source.
- **Nothing the owner entered is touched** (hard rule 10): expected amounts, `created_at` and the marker stay. If the owner removes the source while no
  expenses are stored, the next fetch recreates it under the default name; the row and its name no longer existed.
- **No migration, no contract change**: `income_source.name` and the `builtin` column of the data export already exist.
- **Texts**: `income.builtin.note` and `error.income.built_in` no longer say the source cannot be changed at all; `error.income.built_in` keeps the words
  "kept by the dashboard".
- **Left out**: a forecast that leaves the built-in source out is #621.
