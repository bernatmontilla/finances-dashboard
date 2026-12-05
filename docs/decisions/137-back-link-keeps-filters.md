# #137 Transaction page: back link to the filtered list that keeps the filters

Part of the M7 bundle #548. Left out of #84.

- A row of `/transactions` links to its page with `?back=<the query of the list>` (filters, order
  and page, as `TransactionViews.href` writes them); a plain list (no filter, default order, first
  page) adds nothing, so the link is `/transactions/<id>` as before. The page of an account has no
  list to go back to and adds nothing.
- The page of the transaction shows *Back to the list* with the list's address rebuilt from that
  value: `TransactionViews.listContext` reads it like the list reads its own query, so only the known
  filters, the order and the page survive and the address always starts with `/transactions`. A
  value that carries anything else (another address, an unknown name) drops it: no open redirect.
- Saving something on the page (note, category, no category, transfer actions, put back in the
  inbox, remove split) redirects to the page again, so the forms post `back` along (a hidden field)
  and `redirectOne` puts it back in the address. The split and the payback pages and their
  redirects do not carry it: after them the back link says *All transactions*.
- Nothing is stored: the context lives in the address, so two tabs do not disturb each other.
