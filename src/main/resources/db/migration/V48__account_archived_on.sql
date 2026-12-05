-- The day an account was archived (issue #328, owner decision of planning round 5): from now on archiving stores it, so a past day of net
-- worth can count the account as it was until then. An account archived before this migration keeps null: no date is guessed, and it is
-- left out of the past as it was. Unarchiving clears it. Plain ISO date in the installation's zone, like a booking date.
alter table account add column archived_on text;
