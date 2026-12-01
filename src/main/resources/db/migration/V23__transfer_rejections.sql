-- Proposed transfers the owner said are no pair (issue #148, docs/decisions/148-hand-pairing-and-proposals.md).
-- What the owner decides is a table of its own that a delivery, a sync, an import, the automatic recognition and a migration never
-- write (hard rule 10); only TransferService writes it. This migration only creates the table: it rejects nothing, and changes no row.
-- A rejection belongs to the pair, not to one transaction: a rejected row can still be one side of another proposal.
create table transfer_rejection (
    out_transaction_id integer not null references transactions (id),
    in_transaction_id integer not null references transactions (id),
    set_at text not null,
    primary key (out_transaction_id, in_transaction_id)
);
