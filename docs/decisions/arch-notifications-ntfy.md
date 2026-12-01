# Notifications through ntfy (planning round 4)

**Decision.** Notifications go to one ntfy topic URL: a plain HTTP POST of a short text with a
title, a priority and a link back to the page. The URL is a configuration property under
`finances.outbound`; an access token, when the server needs one, is a file in `secrets/`. The
installer chooses the host (a self-hosted ntfy on the private network, or a public server); it is
the one notification host hard rule 7 allows.

**Content.** A message names what happened and the page, never an amount, counterparty, name or
IBAN, unless the owner turns amounts on in Settings (meant for a self-hosted server). A guard or
unit test checks the default texts carry no amount.

**Once per event.** Each sent notification is stored with its kind and the thing it is about, so the
same event is not sent again the next day; it is sent again only when the event happens anew (a
new month's budget passed, a consent renewed and ending again).

**Why ntfy.** One HTTP call, no new dependency, a phone app for push, and it can run on the owner's
own network so nothing has to leave it. Email needs an SMTP account and a password; a chat bot
sends everything through a third party.
