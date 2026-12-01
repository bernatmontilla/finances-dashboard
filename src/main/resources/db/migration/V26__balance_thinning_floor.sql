-- Issue #123 (docs/decisions/123-balance-history-chart.md): thinning of bank balances may only delete a row stored after this migration.
-- Before it, a correction by the owner kept the bank columns of the row, so a corrected row cannot be told from a row a bank reported
-- (hard rule 10). `balance_id` is the highest balance id at the time of the migration; ids are never reused (autoincrement).
-- This migration only creates a table with one row: it changes no balance.
create table balance_thinning_floor (
    id integer primary key check (id = 1),
    balance_id integer not null
);
insert into balance_thinning_floor (id, balance_id) values (1, coalesce((select max(id) from balance), 0));
