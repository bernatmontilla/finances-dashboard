# 235: an own IBAN without an account in the demo data

Part of the demo bundle #556 (left out of #149).

- `OwnIbanService.add` registers *Pocket savings (Example Bank)* with `DemoData.OTHER_OWN_IBAN`, and one row of the everyday account (40.00, 7 days back) names it. The service
  recognises at once, so the row is a one-sided transfer (`is_transfer = 1`, no partner) and shows as *Transfer to Pocket savings (Example Bank)*; the own IBANs page has its entry.
- The IBAN is `NL12XMPL0000000005`: the four own IBANs of the fictional table of `AGENTS.md` are all accounts here, so a fifth, built the same way (`XMPL`, a running
  number), is needed for an own IBAN that is not one. Other tests already use that pattern. The table of `AGENTS.md` is left as it is (the lead owns it); the demo's own set
  (`DemoData.IBANS`, which a guard test checks every stored IBAN against) lists the new one.
