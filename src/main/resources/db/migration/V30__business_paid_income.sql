-- Issue #296: private expenses that the business paid for the owner are also income, from one built-in irregular source.
--
-- The source is a stored income_source row marked with `builtin`, so that its expected amounts (the forecast) and its id work like any
-- other source's. What it received is never stored: IncomeService.month reads the expenses of the bookkeeping account when asked.
-- This migration only adds: the column, the unique index and, when the bookkeeping account already holds expenses, the one row.
-- It changes no existing row and no amount. The name is the constant IncomeService.BUSINESS_PAID_NAME (a test keeps them equal).

alter table income_source add column builtin text check (builtin is null or builtin = 'business_paid');

create unique index income_source_builtin on income_source (builtin) where builtin is not null;

insert into income_source (name, kind, builtin, created_at)
select 'Paid by the business', 'irregular', 'business_paid', strftime('%Y-%m-%dT%H:%M:%SZ', 'now')
where exists (select 1 from transactions t join account a on a.id = t.account_id where a.source = 'bookkeeping')
  and not exists (select 1 from income_source where builtin = 'business_paid');
