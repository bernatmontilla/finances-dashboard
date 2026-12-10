-- Issue #601 (docs/decisions/601-private-free-history.md): one snapshot per day of Private free to spend, from the day this shipped. The same
-- pattern as V53 (Business available). Additive only: one new table.
--
-- Not owner-entered, so not exported; it is in a backup only because a backup is the whole database file. `day` is a plain local date in the
-- owner's zone. A row holds the headline's figure as last recorded that day: `free_cents` is the total, `reserved_cents` the open private
-- reservations it used, `stale` 1 when the headline marked it stale. `recorded_at` is the moment (UTC) of the latest write. Only the row of today
-- is ever written; the past is never reconstructed from today's accounts and reservations.
create table private_free_day (
    day text primary key,
    free_cents integer not null,
    reserved_cents integer not null check (reserved_cents >= 0),
    stale integer not null check (stale in (0, 1)),
    recorded_at text not null
);
