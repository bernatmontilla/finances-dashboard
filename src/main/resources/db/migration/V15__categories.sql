-- Categories and the local rules that set them (issue #88, docs/decisions/88-categories-and-rules.md).
-- Following the split of #81: what is derived (the category a rule gave a transaction) is columns on `transactions`, and
-- what the owner enters (categories, rules, a category set by hand) is in tables of its own that a delivery never writes
-- (hard rule 10). This migration only creates tables and columns and seeds the starter categories: it categorises no row.

create table category (
    id integer primary key autoincrement,
    name text not null check (length(trim(name)) > 0 and length(name) <= 60),
    -- null: both scopes
    scope text check (scope in ('private', 'business')),
    archived integer not null default 0 check (archived in (0, 1)),
    created_at text not null
);
-- Two categories never share a name, in any case and archived ones included (the service folds more than ASCII).
create unique index category_name_unique on category (lower(name));

create table category_rule (
    id integer primary key autoincrement,
    position integer not null check (position > 0),
    counterparty text,
    counterparty_iban text,
    description_words text,
    account_id integer references account (id),
    scope text check (scope in ('private', 'business')),
    direction text check (direction in ('in', 'out')),
    category_id integer not null references category (id),
    updated_at text not null,
    check (counterparty is not null or counterparty_iban is not null or description_words is not null)
);
create unique index category_rule_position_unique on category_rule (position);
create index category_rule_by_category on category_rule (category_id);

-- A category the owner chose for one transaction. A delivery, an import, a sync and a rule never write this table.
create table transaction_category (
    transaction_id integer primary key references transactions (id),
    category_id integer not null references category (id),
    set_at text not null
);
create index transaction_category_by_category on transaction_category (category_id);

-- What the rules gave a transaction, derived data. rules_checked is 0 until the rules have been looked at the row.
alter table transactions add column rule_category_id integer references category (id);
alter table transactions add column rule_id integer references category_rule (id);
alter table transactions add column rules_checked integer not null default 0 check (rules_checked in (0, 1));
create index transactions_by_rule_category on transactions (rule_category_id) where rule_category_id is not null;
create index transactions_by_rule on transactions (rule_id) where rule_id is not null;
create index transactions_unchecked on transactions (id) where rules_checked = 0;

-- The starter set, as data: once the owner renames one it is theirs.
insert into category (name, scope, created_at) values
    ('Groceries', 'private', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Housing', 'private', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Energy', 'private', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Health', 'private', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Shopping', 'private', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Eating out', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Insurance', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Telecom', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Transport', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Subscriptions', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Income', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Taxes', null, strftime('%Y-%m-%dT%H:%M:%SZ', 'now')),
    ('Business costs', 'business', strftime('%Y-%m-%dT%H:%M:%SZ', 'now'));
