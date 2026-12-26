-- One currency for the whole installation, the owner's choice (docs/decisions/main-currency.md): the euro unless another one is chosen before the first
-- amount is stored. It is kept beside the theme, so it travels in a backup and in the data export (appearance.csv, last column).
alter table appearance add column currency text not null default 'EUR' check (length(currency) = 3 and currency = upper(currency));

-- Every table with amounts had a column that could only hold EUR. SQLite cannot change a check, and every value in it is the same word, so the column is
-- made again with a check on its form; nothing is lost. A trigger refuses a row in another currency than the installation's, so two never mix.

alter table account drop column currency;
alter table account add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger account_currency_added before insert on account when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger account_currency_changed before update of currency on account when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table balance drop column currency;
alter table balance add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger balance_currency_added before insert on balance when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger balance_currency_changed before update of currency on balance when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table transactions drop column currency;
alter table transactions add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger transactions_currency_added before insert on transactions when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger transactions_currency_changed before update of currency on transactions when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table reservation drop column currency;
alter table reservation add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger reservation_currency_added before insert on reservation when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger reservation_currency_changed before update of currency on reservation when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table fixed_cost drop column currency;
alter table fixed_cost add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger fixed_cost_currency_added before insert on fixed_cost when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger fixed_cost_currency_changed before update of currency on fixed_cost when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table fixed_cost_proposal drop column currency;
alter table fixed_cost_proposal add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger fixed_cost_proposal_currency_added before insert on fixed_cost_proposal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger fixed_cost_proposal_currency_changed before update of currency on fixed_cost_proposal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table income_source drop column currency;
alter table income_source add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger income_source_currency_added before insert on income_source when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger income_source_currency_changed before update of currency on income_source when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table income_proposal drop column currency;
alter table income_proposal add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger income_proposal_currency_added before insert on income_proposal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger income_proposal_currency_changed before update of currency on income_proposal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table budget drop column currency;
alter table budget add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger budget_currency_added before insert on budget when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger budget_currency_changed before update of currency on budget when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table investment_flow drop column currency;
alter table investment_flow add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger investment_flow_currency_added before insert on investment_flow when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger investment_flow_currency_changed before update of currency on investment_flow when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table savings_goal drop column currency;
alter table savings_goal add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger savings_goal_currency_added before insert on savings_goal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger savings_goal_currency_changed before update of currency on savings_goal when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table debt_terms drop column currency;
alter table debt_terms add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger debt_terms_currency_added before insert on debt_terms when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger debt_terms_currency_changed before update of currency on debt_terms when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;

alter table business_fixed_cost drop column currency;
alter table business_fixed_cost add column currency text not null default 'EUR' check (length(currency) = 3);
create trigger business_fixed_cost_currency_added before insert on business_fixed_cost when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
create trigger business_fixed_cost_currency_changed before update of currency on business_fixed_cost when new.currency is not (select currency from appearance where id = 1)
begin select raise(abort, 'another currency than the installation'); end;
