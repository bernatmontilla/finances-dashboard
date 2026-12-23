# 846: accessibility faults and small improvements

Part of the tidy-up that came out of the interface review of December 2026 (the review also led to one warning per cause, issue #846).

**Accessibility**

- The transaction filters send themselves on change. A line before the form says so (WCAG 3.2.2). It is in the page as `hidden` and the script shows it,
  because without the script the button is there and the sentence would be untrue.
- The spoken name of a control has the words that are on the screen (WCAG 2.5.3). Two on the history clean-up did not. `PageStructure` now checks every
  link, button and summary of the demo pages, so the build finds the next one.
- `.notcounted` had an opacity of 0.85, which made its muted text 4.29:1. The heading above the list already says that it is not counted, so the opacity is gone.

**Categories that share a colour.** There are eight category colours and the starter set has thirteen categories. From category 9 on `CategoryColour` adds
the class `cat-alt`: a ring in place of a dot, an outlined light bar in place of a full one. From category 17 on two categories look the same again; more
shapes would be harder to tell apart than the names beside them.

**The bar of a budget has the colour of its state.** This replaces decision 417 (bars in the colour of their category). The bar answers "am I on track", and
an orange category that is on track looked like a warning. The word beside the bar says the same, so the colour is never alone. On *Budgets* a dot before
the name keeps the colour of the category.

**Charts have a scale.** The highest and the lowest value stand beside the picture and the first and the last day under it. They are the edges of the picture,
which the dashed second line can set (`scaleTop`, `scaleBottom`); the caption keeps speaking of the solid line only (issue #707). The labels repeat the
caption, so a screen reader skips them. A line that never changes has no two edges to name and gets no scale.

**To do.** The bar shows what was answered today against what was answered plus what still waits, so *Skip for now* no longer moves it. Without a suggestion the
buttons are called "Choose a category", because there is nothing to choose *another* than.

**The phone menu.** A label never gets less width than it needs, and the bar scrolls inside itself when large text needs more than the screen. That fixes the
overlap of issue #871; its other points stay open.
