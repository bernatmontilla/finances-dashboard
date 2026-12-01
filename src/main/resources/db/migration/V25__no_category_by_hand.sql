-- "No category" by hand (issue #144, docs/decisions/144-no-category-by-hand.md): the transactions the owner said must stay without a category.
-- What the owner enters is a table of its own that a delivery never writes (hard rule 10). A marked row keeps empty rule columns and no rule
-- touches it. This migration creates the table and changes no existing row.

create table transaction_no_category (
    transaction_id integer primary key references transactions (id),
    set_at text not null
);
