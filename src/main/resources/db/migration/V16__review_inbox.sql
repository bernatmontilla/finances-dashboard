-- The review inbox (issue #92, docs/decisions/92-review-inbox.md): the transactions the owner chose to leave without a category.
-- What the owner enters is a table of its own that a delivery never writes (hard rule 10). A mark categorises no row, stops no rule
-- and only takes the row out of the review inbox. This migration creates the table and changes no existing row.

create table transaction_review_skip (
    transaction_id integer primary key references transactions (id),
    set_at text not null
);
