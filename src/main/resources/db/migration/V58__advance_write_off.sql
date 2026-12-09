-- Writing off an advance that will not be paid back (issue #517, docs/decisions/517-write-off-an-advance.md). This migration only creates a table: it
-- changes no existing row. Only AdvanceService writes it, only by the owner's own action; no delivery, sync, import, restore or migration does
-- (hard rule 10). One row per written-off advance; removing the row is the undo.
--
-- Owner-entered data (in a backup, being the whole database file, and in the data export as new columns at the end of advances.csv): an older backup
-- restores with the table empty.

-- amount_cents is what was still open of the advance when it was written off (more than zero): that is what counts as spending, in the booking month
-- of the advance, in the private category the owner picked. A repayment can no longer be linked to a written-off advance, so it stays what it was.
create table advance_write_off (
    advance_id integer primary key references split_advance (id),
    category_id integer not null references category (id),
    amount_cents integer not null check (amount_cents > 0),
    written_off_at text not null
);
