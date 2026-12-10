-- Issue #533 (docs/decisions/533-imported-balance-rows.md): a balance row made from the balance-after column of a CSV file is marked
-- `imported`, so a later file that holds a whole day can complete a day an earlier file only partly held, while a typed, corrected or bank
-- row is never touched (hard rule 10). Every row that exists now is 0: it cannot be told from a typed one, so it is never replaced.
-- A correction by the owner clears the mark. Nothing else changes: the column is not part of the data export or the backup format.
alter table balance add column imported integer not null default 0 check (imported in (0, 1));
