-- Issue #623 (docs/decisions/623-business-paid-name.md): the owner's last chosen name of the built-in income source "Paid by the business" is kept as one
-- stored value, so that a source that is removed (allowed only while no private expense is stored) and made again takes that name back and a rename is
-- never silently lost. Additive only: this migration creates one table and, for an installation whose built-in source was already renamed (#300), copies that name into it.
--
-- Owner-entered data (in a backup, being the whole database file). Only IncomeService writes it, when the owner renames the source, and no sync, import,
-- restore or migration does (hard rule 10). No row means no name was ever chosen (a source that was never renamed leaves no row): the source is then made under IncomeService.BUSINESS_PAID_NAME. The
-- data export has no file for it: the name is a value of income_sources.csv, which keeps its format.
create table business_paid_name (
    id integer primary key check (id = 1),
    name text not null check (length(trim(name)) > 0),
    changed_at text not null
);

-- A name chosen before this table existed is kept too: the stored value starts as the built-in source's own name when it was renamed (it has a changed_at).
insert into business_paid_name (id, name, changed_at)
select 1, name, changed_at from income_source where builtin = 'business_paid' and changed_at is not null and length(trim(name)) > 0 order by id limit 1;
