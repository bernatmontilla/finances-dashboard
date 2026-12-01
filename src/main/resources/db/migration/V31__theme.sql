-- Issue #305 (docs/decisions/305-theme-switch.md): the theme the owner chose in Settings, one row: system (follow the device, the default),
-- light or dark. It is owner-entered data: it travels in a backup (the whole database file) and in the data export (appearance.csv).
-- `changed_at` is the moment (UTC) of the last save and stays empty until the owner first saves.
create table appearance (
    id integer primary key check (id = 1),
    theme text not null default 'system' check (theme in ('system', 'light', 'dark')),
    changed_at text
);
insert into appearance (id, theme) values (1, 'system');
