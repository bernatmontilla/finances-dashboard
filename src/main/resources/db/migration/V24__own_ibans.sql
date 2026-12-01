-- Own IBANs that are not accounts in the dashboard (issue #149, docs/decisions/149-own-ibans.md).
-- The list is what the owner enters by hand: it is written only by OwnIbanService, and a delivery, a sync, an import, the automatic
-- recognition and a migration never write it (hard rule 10). This migration only creates the table: it adds no entry and changes no row.
create table own_iban (
    id integer primary key autoincrement,
    iban text not null,
    name text not null check (length(trim(name)) > 0),
    scope text not null check (scope in ('private', 'business')),
    created_at text not null
);
create unique index own_iban_iban on own_iban (iban);
