# #612: a by-name transfer proposal in the demo data

Left out of #229. Test scope only (`src/test/java/finances/dev`).

- The everyday account pays 150.00 to "Investments (Sample Savings Bank)" with the IBAN `NL36XMPL0000000006`, and the investments account
  (no IBAN in the dashboard) gets a row of 150.00 from the owner with no IBAN, one day later. The IBAN is none of the owner's IBANs here, so
  `recognise()` leaves both rows alone; the whole counterparty name equals the investments account's name, so `TransferService.proposals()`
  proposes the pair (decision 229). Neither row is a transfer until the owner confirms.
- No new account: the investments account already has no IBAN, so the account list, the balance history of every account and the one savings
  account stay as they were. The name and the IBAN are added to the demo's fictional sets, which `DemoDataTest` checks every row against.
- The overview now says "2 possible transfers to confirm" (the one without any IBAN of #148 stays), so two assertions of
  `DemoDataTest.theSetHasTheWorstCasesAProposalAndATransfer` changed with the data, as the spec asks: the proposals are `7,500` and `15,000`
  cents. A new test pins that the 15,000 pair is proposed by name and that neither row is recognised.
