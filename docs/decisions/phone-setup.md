# Messages on a phone, set up in the app

A phone got messages only after the installer had set `finances.outbound.ntfy.url` and restarted the app. The owner can do it in *Settings,
Notifications* now: one button makes an address, the page says how to connect a phone to it, and *Send a test* proves it.

- **The address is a file**, `secrets/ntfy-address` in the data folder: the topic address on the first line and, when a message may link back, the
  address of the dashboard on the second. On a public server the name of the topic is the only secret (`arch-notifications-ntfy.md`), so it is kept
  like the other secrets: readable by the service user only, in no backup and no export, never in a log or an error message. After a restore on
  another machine the owner makes a new one.
- **It wins over the configuration**; removing it goes back to the configured address, or to no messages. The property names and what they do stay
  as they were. A file that holds no usable address counts as none.
- **The random name** has 20 characters from 31 (about 99 bits), without letters and digits that look alike: on an iPhone it is typed over or
  copied. On Android a link opens the ntfy app and subscribes at once.
- **The server is named for an iPhone unless it is ntfy.sh**, which the ntfy apps use by themselves.
- **The public server** is ntfy's own. `finances.outbound.ntfy.public-server` points the button at another one, or hides it when empty; the demo and
  the tests use it to stay on this machine. The button is the owner's choice of a host, as the configuration was the installer's (hard rule 7).
- **The access token stays with its server.** `secrets/ntfy-token` was put there for the configured server, so it is not sent to another host the
  owner chose later. Without a configured address it goes to the one the owner set, but never to the public server of the button: the
  file may be left from a server of before, and an address there needs no token.
- **Amounts and names are switched off when the address moves** to another server that is not on the private network, and the page says so. The owner
  allowed them for the server of that moment; they can switch them on again.
- **A new address leaves a connected phone without messages**, and ntfy accepts messages that nobody reads. The page says so at the buttons that change or
  remove the address, and the steps are open again until a message was sent to the new one.
- **No link by default.** A link needs the address of the dashboard in every message, which tells the server the name of a private host. The owner
  ticks it; the address is the one the browser used for the page (`Origin`), so nothing has to be typed. A configured `click-base-url` is used
  instead and ticks the box. When there is no usable address (a host name with `_`, no `Origin`), the address is saved without a link and the page says so.
- **What a message holds does not change**: no amounts and no names of shops or accounts unless the owner turned that on, with the same warning when the server is not
  on the private network.
- **Changed text**: without an address the page said to read `docs/install.md`; it says now that nothing is sent yet, and has the button. The assertion
  that read the old text reads the new one.
