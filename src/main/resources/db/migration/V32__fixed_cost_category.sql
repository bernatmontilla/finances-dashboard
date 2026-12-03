-- Issue #194 (docs/decisions/194-fixed-costs-committed.md): a fixed cost may carry a category, chosen by hand by the owner. It is owner-entered
-- data: no sync, import or matching writes it, it travels in a backup (the whole database file) and in the data export (fixed_costs.csv).
-- Every existing fixed cost keeps no category.
alter table fixed_cost add column category_id integer references category (id);
create index fixed_cost_by_category on fixed_cost (category_id) where category_id is not null;
