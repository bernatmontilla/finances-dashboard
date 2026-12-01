# One local script file (planning round 4)

**Decision.** The app may serve one script file of its own (`static/app.js`), loaded with
`<script src="/app.js" defer>` from the layout fragment. No inline script, no event-handler
attributes, nothing from another host. Every page works without it: the script only adds
conveniences (values on hover in a chart, keyboard shortcuts in the inbox, a filter that applies
without a reload).

**Why.** The owner asked for a simpler, quicker interface in round 4. Almost all of it (the sidebar,
the phone bar, folding details, the theme switch) is plain HTML and CSS; a few conveniences are not.
One file served from the jar keeps hard rule 7 (nothing loaded from another host) and keeps the
pages fast on a small machine.

**Bound by tests.** The guard test that forbids `<script` in templates is narrowed, not removed: it
allows exactly that one tag in `fragments.html` and still forbids inline script. The page tests
that assert `doesNotContain("<script")` on a whole page (about a dozen, in the `*PagesTest`
classes) would all fail once the layout carries that tag, so they change with it: the spec of #306
replaces them with one shared test helper that asserts *no `<script` except the single
`src="/app.js"` tag, and no inline script*. This is a spec-driven change to those assertions
(hard rule 3), not a loosening: inline script stays forbidden on every page; a new check forbids
`on…=` attributes everywhere (there is none today). The script only reveals text the server rendered
(amounts formatted and texts taken from `messages.properties`, for example in `data-` attributes):
it does no arithmetic on amounts and holds no text a user reads. Page tests keep asserting on the server-rendered HTML, so they prove the
pages work without the script.

**Not chosen.** A front-end framework or build step (a new dependency, and a second way to render
pages). Staying fully script-free (the owner chose the conveniences).
