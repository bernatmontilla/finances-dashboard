-- Issue #534 (docs/decisions/534-removed-imported-day.md): when the owner removes a balance row that a CSV import made, the account and the
-- date are kept here, so importing the same file again does not bring the day back. Written only by AccountService.removeBalance, read only
-- by AccountService.recordImportedBalances; no import, sync, restore or migration writes or deletes a row (hard rule 10). A new table only:
-- no existing row changes. Not part of the data export, like the saved CSV mappings.
create table balance_import_removal (
    account_id integer not null references account (id),
    balance_date text not null,
    removed_at text not null,
    primary key (account_id, balance_date)
);
