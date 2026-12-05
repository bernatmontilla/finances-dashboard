-- Issue #168 (docs/decisions/168-pause-income-source.md): the owner pauses a repeating income source (for example an allowance that stops for a few
-- months) and resumes it, without losing its payer or what it received. Additive only: this migration creates one table and no row.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as income_pauses.csv). Only IncomeService writes it, and no
-- sync, import, restore or migration does (hard rule 10). One row is one stretch of months in which the source expects nothing:
--   from_month   the first month it expects nothing (the month it was paused in);
--   until_month  the first month it expects again (the month it was resumed in); empty while it is still paused.
-- A pause and a resume in the same month leave no row. What was received is never stored (as for all income), so a paused source still counts a
-- payment that arrives from its payer; only what it expects is left out. Past months keep the expectation they had.
create table income_pause (
    id integer primary key autoincrement,
    source_id integer not null references income_source (id) on delete cascade,
    from_month text not null check (from_month glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]'),
    until_month text check (until_month is null or (until_month glob '[0-9][0-9][0-9][0-9]-[0-9][0-9]' and until_month > from_month)),
    created_at text not null,
    unique (source_id, from_month)
);

-- At most one open pause (until_month empty) per source.
create unique index income_pause_one_open on income_pause (source_id) where until_month is null;
