-- Issue #279 (docs/decisions/279-investment-flows-from-transactions.md): a deposit or withdrawal of an investment account that the owner
-- confirmed from a transfer, linked to the transaction it came from, so the same money is never counted twice (by hand and from the
-- transaction). A flow typed by hand has no transaction until the owner links it to one.

-- Nullable and added in place: every existing row keeps its meaning (a flow entered by hand). One transaction backs at most one flow.
alter table investment_flow add column transaction_id integer references transactions (id);
create unique index investment_flow_by_transaction on investment_flow (transaction_id) where transaction_id is not null;

-- "Not a deposit or withdrawal": what the owner rejected is owner-entered data and survives a sync, an import, a restore and a migration
-- (hard rule 10); only the owner's undo deletes a row. The transaction has no `on delete` action, as in V46: only booked rows are read.
create table investment_flow_rejection (
    transaction_id integer primary key references transactions (id),
    rejected_at text not null
);
