// The one local script of the app (issue #306, docs/decisions/arch-local-script.md). Every page works without it: it only shows
// text the server already wrote (in data-label attributes). It does no arithmetic on amounts, holds no text a user reads and
// loads nothing from anywhere.
(function () {
  "use strict";

  // Line charts: the value of the day under the pointer, or the row the keyboard is on.
  function lineChart(figure) {
    var svg = figure.querySelector("svg");
    var readout = figure.querySelector(".chart-readout");
    var rows = Array.prototype.slice.call(figure.querySelectorAll("table.chart-details tbody tr[data-label]"));
    if (!svg || !readout || rows.length === 0) {
      return;
    }
    var current = -1;

    function show(index) {
      current = Math.max(0, Math.min(rows.length - 1, index));
      readout.textContent = rows[current].getAttribute("data-label");
      readout.hidden = false;
    }

    function hide() {
      current = -1;
      readout.hidden = true;
    }

    // The row that stands on the pointer's day: the last one that has started (a step line), else the first.
    function rowAt(event) {
      var box = svg.getBoundingClientRect();
      if (box.width <= 0) {
        return 0;
      }
      var day = ((event.clientX - box.left) / box.width) * svg.viewBox.baseVal.width;
      var found = 0;
      for (var i = 0; i < rows.length; i++) {
        if (Number(rows[i].getAttribute("data-x")) <= day) {
          found = i;
        }
      }
      return found;
    }

    figure.setAttribute("tabindex", "0");
    svg.addEventListener("pointermove", function (event) { show(rowAt(event)); });
    svg.addEventListener("pointerdown", function (event) { show(rowAt(event)); });
    svg.addEventListener("pointerleave", function () {
      if (document.activeElement !== figure) {
        hide();
      }
    });
    // A tap focuses the figure after pointerdown has chosen a day: keep that day, show the newest row only for the keyboard.
    figure.addEventListener("focus", function () {
      if (current < 0) {
        show(rows.length - 1);
      }
    });
    figure.addEventListener("blur", hide);
    figure.addEventListener("keydown", function (event) {
      if (event.target !== figure) {
        return;
      }
      var handled = true;
      if (event.key === "ArrowLeft") {
        show(current < 0 ? rows.length - 1 : current - 1);
      } else if (event.key === "ArrowRight") {
        show(current < 0 ? rows.length - 1 : current + 1);
      } else if (event.key === "Home") {
        show(0);
      } else if (event.key === "End") {
        show(rows.length - 1);
      } else if (event.key === "Escape") {
        hide();
      } else {
        handled = false;
      }
      if (handled) {
        event.preventDefault();
      }
    });
  }

  // Yearly review bars: one readout, moved into the row of the month under the pointer or the focus.
  function bars(list) {
    var readout = document.querySelector("#months > .chart-readout");
    if (!readout) {
      return;
    }

    function show(item) {
      var svg = item.querySelector("svg.bars");
      if (!svg) {
        return;
      }
      item.appendChild(readout);
      readout.textContent = svg.getAttribute("data-label");
      readout.hidden = false;
    }

    list.addEventListener("pointerleave", function () {
      if (!list.contains(document.activeElement)) {
        readout.hidden = true;
      }
    });

    Array.prototype.forEach.call(list.querySelectorAll("li"), function (item) {
      if (!item.querySelector("svg.bars")) {
        return;
      }
      item.addEventListener("pointerenter", function () { show(item); });
      item.addEventListener("focusin", function () { show(item); });
    });
  }

  Array.prototype.forEach.call(document.querySelectorAll("figure.line-chart"), lineChart);
  Array.prototype.forEach.call(document.querySelectorAll("#months ul.year-months"), bars);
})();
