-- Issue #846 (docs/decisions/846-pages-only-when-used.md): which saving and budget pages the menu shows. `used` (the default) leaves out the ones without
-- anything in them, `all` shows every one. It is the owner's choice: it travels in a backup and in the data export (appearance.csv, column menu_pages).
alter table appearance add column menu_pages text not null default 'used' check (menu_pages in ('used', 'all'));
