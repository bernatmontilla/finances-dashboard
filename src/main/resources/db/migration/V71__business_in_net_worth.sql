-- How the business counts in net worth (docs/decisions/business-in-net-worth.md): `available` (the default) is Business available instead of the balances of
-- the business current and savings accounts, `accounts` is those balances, `none` leaves the business out. It is the owner's choice: it travels in a backup
-- and in the data export (appearance.csv, column net_worth_business).
alter table appearance add column net_worth_business text not null default 'available' check (net_worth_business in ('available', 'accounts', 'none'));
