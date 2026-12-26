-- Backups the app makes by itself (docs/decisions/automatic-backups.md). How often, how many are kept and where are the owner's choices, so they stand with
-- the others; a null folder is the folder "backups" in the data folder. Every week by default: a copy nobody has to think of is the reason they exist.
alter table automation_settings add column backup_every text not null default 'week' check (backup_every in ('off', 'day', 'week'));
alter table automation_settings add column backup_keep integer not null default 4 check (backup_keep between 1 and 60);
alter table automation_settings add column backup_folder text;

-- How the last ones went, one row: what the app noted, not what the owner entered, so it is not in the data export.
create table automatic_backup_state (
    id integer primary key check (id = 1),
    since text not null,
    last_ok_at text,
    failing_since text,
    failed_at text,
    failed_reason text
);
insert into automatic_backup_state (id, since) values (1, strftime('%Y-%m-%dT%H:%M:%SZ', 'now'));
