# Settings opens a short menu, a category is one line, and the app has an icon

The owner chose these from a list of tidy-up points (December 2026).

**Settings.** `/settings` redirected to the categories, so Settings opened on the longest of its pages
(five phone screens). It is a page of its own again: six links, each with one line about what is
there. The tabs on the pages stay as they are (#730). The `data-moved-*` map that sends an old
`/settings#section` link to its new place moved from the tabs to this menu, because the redirect that
carried the fragment is gone.

**Categories.** A category is one line: its dot, its name and how many transactions show it (the count of
`rowsPerCategory`, so a move between own accounts does not count). The
line opens what it had below it: the scope, the counts that are not zero, and its changes. The links to
the rules, the clean-up and the review stand on one line, with a link to *Add a category*.

**The icon.** Three rising white bars on the accent colour, drawn for this app: PNG files of 180, 192
and 512 px for the browser tab and the home screen of a phone, and `manifest.json`, so a shortcut opens
without the bars of the browser where the phone allows that. No SVG file: it must name a namespace that
looks like an address of another host, which the guard on hard rule 7 refuses. All served by the app itself (hard rule 7). The
name "Finances" in the manifest is outside `messages.properties`, because a static file cannot read it. No service worker:
a figure from a cache would be a figure without its age (hard rule 9).
