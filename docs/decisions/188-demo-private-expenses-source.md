# 188: a private-expenses source fake in the demo

Part of the demo bundle #556 (left out of #111; waited for #117).

- `DemoApplication` starts a `FakePrivateExpensesSource` (the fake of #117, reused as it is) on a local port, points `finances.outbound.private-expenses.url` at it and answers the
  expenses of `DemoData.bookkeepingExpenses` (#299) in the shape of `docs/contracts/private-expenses-source.md`, `as_of` now. After the fill it runs the service's own `test()`, so
  Settings shows the source as configured, its list's age and a fetch; the fetch goes through the real client, mapping and storing.
- The expenses are stored by the fill already (#299), so the fetch finds them stored and changes only their raw text: nothing is stored twice and nothing is marked removed
  (a test checks the count and that none is `no_longer_reported_at`). All three are inside the 90 days the daily fetch asks for.
- No token file: the token is optional in the contract, and a token over plain http to a local host is only a notice for another host; the demo has nothing to hide from itself.
- Nothing leaves the machine (hard rule 7): the address is `127.0.0.1`; `DemoApplication.arguments` takes the new address, and the guard test of the arguments checks that every
  address in it is local, as before.
- `DemoDataTest` starts the same fake and fetches once in its fill. The two arguments tests got the new parameter; their assertions are unchanged.
