# 371: more Content-Security-Policy directives

#306 added only `script-src 'self'`. Every response now carries
`default-src 'self'; script-src 'self'; style-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'` (`ContentSecurityPolicyFilter`, still set before anything else can answer).

- **Checked first, as the issue asks.** No template or static file uses a `style` attribute, a `<style>` element, a `<base>`, an image, a font, a `data:` address or an address on another host, and
  `app.js` sets no style. The demo app was crawled in Chromium (150 pages, every link reachable from the overview, light theme) listening for `securitypolicyviolation` and console
  messages: none. The same listener does report a blocked inline style, so the check can fail.
- **A guard test keeps it true** (`GuardTest.noTemplateOrStaticFileNeedsWhatTheContentSecurityPolicyRefuses`): a new `style=`, `<style>`, `<base>`, off-host or `data:` address, or a script that
  sets a style fails the build with file name, instead of failing in the owner's browser. SVG bars use presentation attributes (`width="N%"`), which `style-src` does not touch.
- **Choices.** `base-uri 'none'` (no page uses `<base>`), `frame-ancestors 'none'` (the app is never framed). `form-action` is not added: it is not in the issue, and a post that is redirected is the
  kind of thing a later check should try on its own.
- **Assertion changed (hard rule 3, the spec changes the header):** `ErrorPagesAndOriginTest.everyAnswerAllowsScriptsOnlyFromTheAppItself` compared the header as an exact Optional value
  (`script-src 'self'` alone); it now checks the directive is in the header, and a new test checks the whole set on a page, a stylesheet, a script, an error page and the refusal of a cross-site post.
