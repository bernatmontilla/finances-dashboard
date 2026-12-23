-- The first setup list on Today (docs/decisions/first-setup-list.md): when the owner hid it (UTC), empty while it may be shown. A choice about what
-- the pages show, so it is kept beside the theme and travels with it in a backup and in the data export (appearance.csv, last column).
alter table appearance add column setup_hidden_at text;
