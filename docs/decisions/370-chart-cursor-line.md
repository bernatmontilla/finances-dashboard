# 370: the chart cursor line

- **How the script moves it without inline styles.** The line is an SVG element the server writes into every line
  chart (`<line class="chart-cursor" x1="0" x2="0" y1="0" y2="100">`), hidden by the stylesheet. The script sets its
  two geometry attributes `x1` and `x2` with `setAttribute` to the `data-x` of the row the readout shows (a number
  the server already wrote, in the unit of the path data) and adds the class `shown`. It never touches `style`,
  `cssText` or markup. A guard test (`GuardTest.theLocalScriptSetsNoStyleAndWritesNoMarkup`) fails when `app.js`
  holds `.style`, `cssText`, `setAttribute('style'`, `innerHTML` or `insertAdjacentHTML`, so the rule is kept by the build.
- The line stands where the readout says: at the row that has started (a step line), the same row on pointer, tap and
  keyboard. It is drawn on the same scale as the paths, so it lines up whatever the width. It hides with the readout.
- Without the script the line is never shown (`display: none` is the default): nothing is lost, the Details table
  holds the same values.
- The cursor is not colour alone: it is a thin line in the text colour, and the readout names the day and the value in words.
