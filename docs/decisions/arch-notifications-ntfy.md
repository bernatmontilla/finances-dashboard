# Notifications through ntfy (planning round 4)

**Decision.** Notifications go to one ntfy topic URL: a plain HTTP POST of a short text with a
title, a priority and a link back to the page. The URL is the configuration property
`finances.outbound.ntfy.url`; an access token, when the server needs one, is a file in `secrets/`.
The link is built from the optional property `finances.outbound.ntfy.click-base-url`, the address
the dashboard is reached at on the private network; without it a message carries no link. That
address (a private host name) is then visible to the ntfy server, which the install guide says. The
installer chooses the host (a self-hosted ntfy on the private network, or a public server); it is
the one notification host hard rule 7 allows.

**Content.** By default a message names the kind of event and the owner's own labels for a
category, budget or savings goal, never an amount, counterparty, fixed-cost or account name, person
or IBAN. Those labels are sent as typed (the owner could type a name or an amount in one), which
Settings says next to the switch. The switch *include amounts and names* in Settings (meant for a
self-hosted server) adds amounts, fixed-cost and account names and counterparties; a person's name
and an IBAN are never sent, in any mode. Settings warns when the switch is on and the host is not on
the private network. A unit test builds every kind of message with the switch off and checks it
holds none of these, and with it on checks it holds no person's name or IBAN.

**Logs.** A failed send logs only the kind of event and the HTTP status (hard rule 11), never the
request body, which holds amounts and names when the switch is on.

**Once per event.** Each sent notification is stored with its kind and the thing it is about, so the
same event is not sent again the next day; it is sent again only when the event happens anew (a
new month's budget passed, a consent renewed and ending again).

**Why ntfy.** One HTTP call, no new dependency, a phone app for push, and it can run on the owner's
own network so nothing has to leave it. Email needs an SMTP account and a password; a chat bot
sends everything through a third party.
