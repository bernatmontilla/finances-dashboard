# The transactions list: lower rows, and a category changed in one tap

The owner chose this from a list of tidy-up points (December 2026). On a phone the first transaction
came after a full screen of filters and totals and a row was 180 px high; changing a category meant
opening the transaction, a select, and a button that sat behind the bottom menu.

**Rows.** On a phone a row is three lines: the name beside the amount, the description beside the
category, and the date with the account across the whole row (still never cut, #845). The whole row is
the link to the transaction (the `::after` of its name); the category is a second target above it, as
high as any control though it looks lower. "Set by a rule" and "name completed" show from the tablet
width up and on the transaction page. Sorting by description, category or account is offered from the
tablet width up; an order already chosen there still shows on a phone.

**Above the list.** The month and account selects say themselves what they are, so on a phone their
labels are for a screen reader only; the search keeps its label beside it. "Clear filters" shows only
when there is a filter, and "All transactions, no filter" is gone: no chip means no filter. The age of
the private expenses stands under the list, and above it as before when it is out of date or its source
changed (hard rule 9).

**The category.** A category in a row leads to where it is changed, no longer to the list of that
category; that list is a link in the dialog and stays the link on the transaction page. Without the
script it opens the transaction at its category. With the script it opens one `<dialog>` for the whole
page, with a button per active category in the order of their names. One tap posts to the existing
`/transactions/{id}/category` with `return=list`; the answer is the same list at the same row, marked.
One dialog and not a form per row: 13 buttons on 50 rows would make the page heavy on a small machine.
In the order of names and not of use, because that needs no count over every transaction and a button
then keeps its place. The script hides the categories that do not fit the scope of the row's account;
the server refuses them whatever the page shows.

A row can leave the list with its new category (the list of transactions without one): the script posts
the row beside it as `near`, and the page comes back there. While choosing several rows a category is
plain text and a tap on a row ticks it, so no tick is lost. The table of an account page has no dialog:
a category there opens the transaction at its category.

**The transaction page** offers the most used categories as buttons on every transaction (before: only
on one that was filed automatically) and folds the complete list under "All categories".

**Not chosen.** Saving in the background: the script stays a convenience without requests of its own
(`arch-local-script.md`).
