-- Issue #482 (docs/decisions/482-fixed-cost-transfer-by-hand.md): the owner can mark a fixed cost as a transfer to one of their own accounts
-- when its IBAN cannot show it (an account without an IBAN, or a payee IBAN not in the list of own IBANs). Additive only: one column, no row marked.
--
-- Owner-entered data (in a backup, being the whole database file). Only the owner's form on FixedCostService writes it; no sync, import, matching,
-- proposal, restore or migration does (hard rule 10). 0 = not marked, 1 = marked.
alter table fixed_cost add column transfer_by_hand integer not null default 0 check (transfer_by_hand in (0, 1));
