# Spanish bank texts: the shop, the person or the company in the description

A Spanish bank often puts the shop of a card purchase, and the other side of a transfer, only in the description, with the town and the
card number around it. `CleanText` knew the Dutch and SEPA forms only (#81), so such a row had no counterparty: no rule on a payee, no
suggestion and no fixed cost could recognise it.

`SpanishText` adds three patterns behind the Dutch ones, under the rules of `81-clean-counterparty.md`: what was delivered is never
changed, a delivered name or IBAN always wins, and when unsure the delivered text stays.

| Pattern | Forms | Counterparty |
|---|---|---|
| `es-card` | `COMPRA EN`, `COMPRA INTERNET EN`, `PAGO MOVIL EN`, `PAGO CON TARJETA EN`, `TRANSACCION CONTACTLESS EN` + `<shop>, <town>, TARJ…`; `COMPRA TARJ. <card> <shop>-<town>` | the shop, without the town and the card number |
| `es-transfer` | `TRANSFERENCIA [INMEDIATA] A FAVOR DE`, `BIZUM A FAVOR DE / DE / A / ENVIADO A / RECIBIDO DE`, `TRANSFERENCIA DE <name>, CONCEPTO …` | the person or company |
| `es-debit` | `ADEUDO RECIBO <name>`, `RECIBO <name> Nº RECIBO …` | who collected it, without the receipt number and the reference |

- **The description stays whole**, unlike in the Dutch patterns. Without a counterparty, a rule on words of the description was the only way to
  give such a row a category; cutting the description would take that category away.
- There is no public documentation of these texts. The forms are those seen in public code that reads exports of several large Spanish banks. A form
  that is missing leaves the delivered text, which is what happened before.
- The town is left out because it would make two payees of one shop. It is only left out where the form shows where it starts: before the card
  (`, <town>, TARJ`) or after the last hyphen behind a masked card number. Elsewhere a comma or a hyphen stays part of the name.
- Not read, because the text names nobody for sure: `TRANSFERENCIA DE AHORRO`, `TRANSFERENCIA A SU FAVOR`, `RECIBO TARJETA`, a cash
  withdrawal, a fee, and any text whose rest still holds a card number or a date.
- The letters stay as delivered (`CORNER GROCERY`): rules and matches fold case already.
- `CleanText.VERSION` is 2, so every stored row is derived again once, in the background after the first start. A row whose counterparty changes
  is looked at by the rules again; what the owner chose stays (`CleaningService`).
