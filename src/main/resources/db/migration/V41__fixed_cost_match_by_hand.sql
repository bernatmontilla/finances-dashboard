-- The owner chooses the transaction of a fixed cost's month by hand (issue #68).
--
-- `chosen_by_hand` is 1 on a link the owner made or changed in the picker and 0 on one that matching made. A chosen link is the owner's
-- word (hard rule 10): matching never moves it, and a change of the fixed cost's terms does not drop it. The unique index on the
-- transaction (V11) still holds, so a chosen transaction marks at most one fixed cost's month.
alter table fixed_cost_match add column chosen_by_hand integer not null default 0 check (chosen_by_hand in (0, 1));
