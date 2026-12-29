# An AI assistant can read and edit the dashboard

The owner wants to ask an AI assistant such as Claude about their money, and let it do the tidying: categories, rules, budgets. *Settings, AI assistant*
switches that on. The app calls no assistant; the assistant connects to the app.

- **The Model Context Protocol (MCP)** at `POST /mcp`, because Claude Code and other assistants connect to it without anything to install or write. It is
  JSON-RPC over HTTP and small enough to write by hand, so there is no new dependency. The app speaks revision 2026-07-28, which has no session, and the ones
  before it that begin with `initialize` (2025-03-26 to 2025-11-25), because clients of both kinds are in use. One request gives one JSON answer; there is no stream.
- **Off by default.** While it is off the address answers 404. Every request needs the key as a bearer token, and without it nothing is read. The
  own-address and same-origin filters stand in front of it as in front of every page.
- **The key is shown once.** The data folder keeps its SHA-256 and the level (`secrets/assistant-access`), in no backup. The key is random (256 bits), so a
  plain hash is enough. The app has no login of its own; the key does not protect the pages, it keeps the assistant to its level and lets the owner end it.
- **Two levels**, *read only* and *read and edit*. A tool that changes something is not listed and not run at *read only*.
- **The figures are the ones of the pages**, from the same services, with their age: when the bank delivered last, which accounts are out of date and why a
  month may be incomplete (hard rule 9). Spending is private spending, as on the pages, and the answers say so.
- **What it reads leaves the machine**, to the company behind the assistant. The page says so before the button. Names and amounts are in it, because the
  questions are about them. Everything shaped like an IBAN is masked in every answer (`IbanText`), in descriptions and notes too, also with odd spaces, dots or dashes, and no other account number field is given. A limit: the search looks in the text as it
  is stored, so an assistant that already has a number can find out whether it occurs.
- **What it can change** is what the owner would do on the categorising pages: set or clear a category, categorise the older payments of a payee, add a rule,
  add or rename a category, write a note, set a budget. The same services with the same checks do it. Left out on purpose: everything about money moves, bank
  links, sources, settings, deleting, merging or archiving categories, splits, fixed costs, reservations and goals. Add one when the owner misses it.
- **A change can be put back.** A change and what was there before go into `assistant_change` in one database transaction. Putting it back touches only
  what still is exactly as the assistant left it, the moment of the choice included, so a later choice of the owner stays, also the same one made again (hard
  rule 10). It restores the choices of before all at once, with their own moment (`CategoryService.putBack`): one by one, the app would file each payment again
  from the choices of the assistant that still stand. One limit: an added category that something uses, or that ever had a budget, stays.
- **A choice of the assistant counts as the owner's.** The app files payments of a familiar payee by itself after a few equal choices, and it learns from these
  too. The answer says how many were filed, and putting the change back takes those out again as well.
- **Text written by strangers** (payee names, descriptions) can try to give an assistant orders. It is told to treat those as data, there is no tool that
  moves money or deletes, and the owner sees every change in the list.
- **A note with an IBAN is not replaced**: the assistant sees it masked and would write the mask over the number.
- **Nothing of a request or an answer is logged**; a tool that fails is logged by its name and the kind of error.
- **Where it works from**: a computer on the private network with Claude Code, for example. Connectors on claude.ai and in the Claude apps are called from
  Anthropic's servers and need a public address, which this app must not have (`docs/install.md`).
