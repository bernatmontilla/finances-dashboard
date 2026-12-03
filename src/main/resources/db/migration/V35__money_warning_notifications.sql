-- Issue #320 (docs/decisions/320-money-warning-notifications.md): notifications about money warnings. Additive only: a column with a default and a
-- new table; no existing row changes value.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as the last column of notification_settings.csv):
--   notification_settings.free_to_spend_below_cents: the threshold, in cents, below which "Private free to spend" is announced. 0 (the default, and
--   what an older backup gets) means only below zero.
alter table notification_settings add column free_to_spend_below_cents integer not null default 0
    check (free_to_spend_below_cents between 0 and 100000000);

-- Not owner-entered, so not exported (like notification_sent): one row per kind of warning that is on now. `started_at` is the moment (UTC) the
-- figure first went below its line; the event's subject is built from it, so the same episode is sent once and a later one sends again. The row is
-- deleted when the figure is back above the line.
create table notification_episodes (
    kind text primary key,
    started_at text not null
);
