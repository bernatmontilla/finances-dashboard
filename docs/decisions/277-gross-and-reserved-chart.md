# 277: gross balance and reserved lines over time on the business build-up page

Left out of #42 with no spec; this is what was built.

- One chart under the after-tax chart: the **gross balance** as the line and **what was held back** (the sum of the reserved lines of the
  value) as the second, dashed line, on one scale. The data is what #18 already stores (`after_tax_value`, `after_tax_reserved`); a GET
  reads it and never asks the source. One value per local day and the same gaps and ends as the after-tax chart (decision 42).
- A day whose value came without a gross balance is a break in the gross line. A day whose value came **without any reserved line** is a
  break in the reserved line, never zero: the contract makes `reserved` optional, so "no lines" is not "nothing held back". Without any gross
  balance in the history the section is absent; with one day only it says a chart needs two.
- The reserved lines are not drawn one by one (VAT, income tax …): one line for their sum. A table per label is a later issue if wanted.
- `LineChart` got a `second` kind (`putIn`, the default, or `reserved`) so the caption, the table header and the hover text say what the
  dashed line is. The shared gap note stays; the section adds one sentence on the optional lines.
- This chart is not *Business available* over time (#276, see there): that figure also subtracts the app's own reservations.
