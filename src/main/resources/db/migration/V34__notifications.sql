-- Issue #318 (docs/decisions/318-notification-channel.md): the notification channel (ntfy). This migration only creates tables: it sends nothing and
-- changes no existing row.
--
-- Owner-entered data (a backup carries all four tables, being the whole database file; the data export has the first two,
-- notification_settings.csv and notification_switches.csv):
--   notification_settings: one row, whether a message may carry amounts and names (the switch "include amounts and names", off by default).
--     `changed_at` is the moment (UTC) of the last save and stays empty until the owner first saves.
--   notification_switches: one row per kind of notification the owner switched on or off. A kind with no row is on.
create table notification_settings (
    id integer primary key check (id = 1),
    include_amounts_and_names integer not null default 0 check (include_amounts_and_names in (0, 1)),
    changed_at text
);
insert into notification_settings (id, include_amounts_and_names) values (1, 0);

create table notification_switches (
    kind text primary key,
    enabled integer not null check (enabled in (0, 1)),
    changed_at text not null
);

-- Not owner-entered: a record of what left the machine, written only by NotificationService.
--   notification_sent: one row per event that was sent, so the same event is never sent twice. `subject` holds ids and periods only (for
--     example budget:12:2026-11), never a name or an amount.
--   notification_attempts: the newest sends and how they ended (a code, never a message), pruned to the newest 20 on each insert.
create table notification_sent (
    id integer primary key,
    kind text not null,
    subject text not null,
    sent_at text not null,
    unique (kind, subject)
);

create table notification_attempts (
    id integer primary key,
    at text not null,
    kind text not null,
    outcome text not null check (outcome in ('ok', 'failed')),
    reason text,
    status integer
);
