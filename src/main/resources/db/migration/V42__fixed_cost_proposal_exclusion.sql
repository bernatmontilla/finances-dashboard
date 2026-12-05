-- The owner excludes a single charge from fixed cost proposals (issue #133).
--
-- A one-off charge can sit in a run of charges that repeat, and then the proposal's amount or dates are wrong. The owner says "this one is not
-- part of it": the transaction is left out when proposals are worked out, so the run is found again without it. Only the owner's undo deletes a
-- row (hard rule 10), never a sync, an import, detection or a migration; it goes with its transaction (`on delete cascade`, which no booked
-- charge ever triggers: the one delete of a transaction removes pending bank rows only).
create table fixed_cost_proposal_exclusion (
    transaction_id integer primary key references transactions (id) on delete cascade,
    excluded_at text not null
);
