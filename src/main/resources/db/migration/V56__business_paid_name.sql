-- Issue #623 (docs/decisions/623-business-paid-name.md): the owner's last chosen name of the built-in income source "Paid by the business" is kept as one
-- stored value, so that a source that is removed (allowed only while no private expense is stored) and made again takes that name back and a rename is
-- never silently lost. Additive only: this migration creates one table and no row.
--
-- Owner-entered data (in a backup, being the whole database file). Only IncomeService writes it, when the owner renames the source, and no sync, import,
-- restore or migration does (hard rule 10). No row means no name was ever chosen: the source is then made under IncomeService.BUSINESS_PAID_NAME. The
-- data export has no file for it: the name is a value of income_sources.csv, which keeps its format.
create table business_paid_name (
    id integer primary key check (id = 1),
    name text not null check (length(trim(name)) > 0),
    changed_at text not null
);
