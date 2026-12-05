# 237: edit an own IBAN entry in place

Left out of #149 (`149-own-ibans.md`, which said "add and remove only"). Part of the bundle #549.

## What was decided

- **Name and scope can be edited; the IBAN cannot.** Another IBAN is another entry: remove and add it. The entry keeps its id and its
  `created_at`. `OwnIbanService.update(id, name, scope)` uses the same checks as `add` (name not blank, at most 100 characters, scope
  private or business) through shared helpers, and stores nothing when it refuses or when nothing changed.
- **Recognition runs again only when the scope changed.** A name is read when a page is shown (`Transfer.ownAccountName`), so it needs no
  recognition; the scope decides what is income (decision 149), so a changed scope runs `TransferService.recognise()` at once, as `add` and
  `remove` do. What the owner decided about a row is never changed by it (hard rule 10); a test covers it.
- **The scope edit is the same as removing the entry and adding it again**, which is what the issue asks for. It does not check, as an
  account's scope change does (#531, #503), whether a row that stops being a transfer carries a category choice of another scope: `remove`
  never did either, so that gap is the same for both and is filed as its own issue rather than built into this part.
- **A page of its own, no script.** `GET /transfers/own-ibans/{id}/edit` shows the IBAN (read-only text), the name and the scope;
  `POST /transfers/own-ibans/{id}` saves and redirects to the list; a refusal shows the page again with the message beside the field and
  what was typed (the field errors of the add form are reused). An unknown id is a 404 on both. The list has an *Edit* link per entry
  with the name in its `aria-label`, like *Remove*.
- **Logging**: "Changed an own IBAN" only; never the IBAN or the name (hard rule 11).

## Tests

`OwnIbanServiceTest` (edit in place, refusals store nothing, the name shows and the scope changes what is income at once, an owner's
decision survives, the log) and `TransfersPagesTest` (the page, a refusal, the save, 404).
