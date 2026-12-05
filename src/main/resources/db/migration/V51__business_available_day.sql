-- Issue #276 (docs/decisions/276-business-available-history.md): one snapshot per day of Business available, from the day this shipped.
-- Additive only: one new table.
--
-- Not owner-entered, so not exported (like notification_episodes); it is in a backup only because a backup is the whole database file.
-- `day` is a plain local date in the owner's zone. A row holds the headline's figure as last recorded that day: `available_cents` is the
-- total, `reserved_cents` the open business reservations it used, `stale` 1 when the headline marked it stale. `recorded_at` is the moment (UTC)
-- of the latest write. Only the row of today is ever written; the past is never reconstructed from today's reservations.
create table business_available_day (
    day text primary key,
    available_cents integer not null,
    reserved_cents integer not null check (reserved_cents >= 0),
    stale integer not null check (stale in (0, 1)),
    recorded_at text not null
);
