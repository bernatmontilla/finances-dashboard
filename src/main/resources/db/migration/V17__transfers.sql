-- Transfers between the owner's own accounts (issue #96, docs/decisions/96-transfers.md).
-- Following the split of #81 and #88: what is derived (which rows are a transfer, and the other side of a pair) is columns on
-- `transactions`, written only by TransferService; what the owner decides (this is a transfer, this is not) is a table of its own
-- that a delivery, an import, a sync and the automatic recognition never write (hard rule 10). This migration only adds: it marks no row.

alter table transactions add column transfer_with integer references transactions (id);
alter table transactions add column is_transfer integer not null default 0 check (is_transfer in (0, 1));
-- One transaction is on one side of one pair at most.
create unique index transactions_transfer_with_unique on transactions (transfer_with) where transfer_with is not null;
create index transactions_by_transfer on transactions (id) where is_transfer = 1;

create table transfer_choice (
    transaction_id integer primary key references transactions (id),
    choice text not null check (choice in ('transfer', 'not_transfer')),
    -- the other side, when the owner broke an automatic pair
    with_transaction_id integer references transactions (id),
    set_at text not null
);
