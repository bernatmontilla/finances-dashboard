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
    // The cursor line stands on the day of the row the readout shows. It is moved by two geometry attributes the server named (data-x), never by a style.
    var cursor = svg.querySelector(".chart-cursor");
    var current = -1;

    function show(index) {
      current = Math.max(0, Math.min(rows.length - 1, index));
      readout.textContent = rows[current].getAttribute("data-label");
      readout.hidden = false;
      if (cursor) {
        var x = rows[current].getAttribute("data-x");
        cursor.setAttribute("x1", x);
        cursor.setAttribute("x2", x);
        cursor.classList.add("shown");
      }
    }

    function hide() {
      current = -1;
      readout.hidden = true;
      if (cursor) {
        cursor.classList.remove("shown");
      }
    }

    // The row that stands on the pointer's day: the last one that has started (a step line), else the first.
    function rowAt(event) {
      // The plot is the content box: the border and padding of the svg are not part of the viewBox.
      var box = svg.getBoundingClientRect();
      var style = window.getComputedStyle(svg);
      var left = box.left + (parseFloat(style.borderLeftWidth) || 0) + (parseFloat(style.paddingLeft) || 0);
      var width = box.width - left + box.left - (parseFloat(style.borderRightWidth) || 0) - (parseFloat(style.paddingRight) || 0);
      if (width <= 0) {
        return 0;
      }
      var day = ((event.clientX - left) / width) * svg.viewBox.baseVal.width;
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

  // Review inbox shortcuts (issues #403, #725): they press the buttons the server already put on the row (a row of the table) or on the card. Enter on the row itself accepts its suggestion,
  // 1 to 9 choose the category the server listed in the row's data-digits (ids, in the order of the keys), s leaves it uncategorised, ? opens the help.
  // Nothing happens while a field or list has focus, and a row without a suggestion or without that digit ignores the key.
  function inbox(list) {
    function typing(element) {
      var tag = element && element.tagName;
      return tag === "INPUT" || tag === "SELECT" || tag === "TEXTAREA" || (element && element.isContentEditable === true);
    }

    function press(row, selector) {
      var button = row.querySelector(selector);
      if (!button) {
        return false;
      }
      button.click();
      return true;
    }

    function choose(row, digit) {
      var ids = (row.getAttribute("data-digits") || "").split(",");
      var form = row.querySelector("form.pick");
      var select = form && form.querySelector("select");
      if (!select || digit > ids.length || ids[digit - 1] === "") {
        return false;
      }
      select.value = ids[digit - 1];
      if (select.value !== ids[digit - 1]) {
        return false;
      }
      if (typeof form.requestSubmit === "function") {
        form.requestSubmit();
      } else {
        form.submit();
      }
      return true;
    }

    // The card of To do (issue #725): Enter accepts the suggestion (only with focus on the heading or the card itself, never on a control), 1 to 6 press
    // the category buttons in the order of the card's data-digits (ids), s presses "Skip for now". The server wrote every button and every text.
    function card(card, event) {
      var handled = false;
      if (event.key === "Enter" && (event.target === card || event.target.id === "current")) {
        handled = press(card, "button[data-accept]");
      } else if (event.key === "s") {
        handled = press(card, "a[data-skip]");
      } else if (/^[1-6]$/.test(event.key)) {
        var ids = (card.getAttribute("data-digits") || "").split(",");
        var id = ids[Number(event.key) - 1];
        handled = id ? press(card, ".one-pills button[value=\"" + id + "\"]") : false;
      }
      return handled;
    }

    document.addEventListener("keydown", function (event) {
      if (event.defaultPrevented || event.ctrlKey || event.metaKey || event.altKey || typing(event.target)) {
        return;
      }
      var handled = false;
      var closest = event.target.closest ? function (selector) { return event.target.closest(selector); } : function () { return null; };
      if (event.key === "?") {
        // Only with focus on a row or on the help itself (single-character shortcuts are never global, WCAG 2.1.4).
        var help = document.querySelector("main details.help");
        var inside = closest("table.inbox-table tbody > tr") || closest("details.help");
        if (help && inside) {
          help.open = !help.open;
          handled = true;
        }
      } else {
        var row = closest("table.inbox-table tbody > tr");
        var one = closest("section.one");
        if (row) {
          if (event.key === "Enter" && event.target === row) {
            handled = press(row, "form.suggest button[type=submit]");
          } else if (event.key === "s") {
            handled = press(row, "form.skip button[type=submit]");
          } else if (/^[1-9]$/.test(event.key)) {
            handled = choose(row, Number(event.key));
          }
        } else if (one) {
          handled = card(one, event);
        } else {
          return;
        }
      }
      if (handled) {
        event.preventDefault();
      }
    });
  }

  // Transactions filter (issue #373): the form is submitted when a field is changed (a select, a date, a box ticked, an amount, or the search box
  // left), so its buttons are not needed and are hidden. A form with data-submit="button" (the search of the close page, issue #850) is left alone: its Search button stays visible. The page reloads; without this script the form and its buttons work as they always did.
  function filterForm(form) {
    var sent = false;
    var timer = null;
    var KEY = "filter-focus";

    function keyOf(field) {
      return field.id || (field.name + "=" + field.value);
    }

    function remember(field) {
      try {
        window.sessionStorage.setItem(KEY, keyOf(field));
      } catch (e) {
        // No storage (a private window): the focus is simply not given back.
      }
    }

    function restore() {
      var wanted = null;
      try {
        wanted = window.sessionStorage.getItem(KEY);
        window.sessionStorage.removeItem(KEY);
      } catch (e) {
        return;
      }
      if (!wanted) {
        return;
      }
      Array.prototype.some.call(form.elements, function (field) {
        if (field.name && keyOf(field) === wanted) {
          // More filters is folded when the page opens; someone who was choosing in it stays in it.
          var fold = field.closest("details");
          if (fold) {
            fold.open = true;
          }
          field.focus();
          return true;
        }
        return false;
      });
    }

    function send() {
      if (sent) {
        return;
      }
      sent = true;
      // Only to tell the change of a box from the Enter that follows it: free again a moment later, so an aborted load never blocks the form.
      window.setTimeout(function () { sent = false; }, 1500);
      if (typeof form.requestSubmit === "function") {
        form.requestSubmit();
      } else {
        form.submit();
      }
    }

    form.addEventListener("submit", function () {
      sent = true;
      window.clearTimeout(timer);
      window.setTimeout(function () { sent = false; }, 1500);
    });
    // A page that comes back from the back-forward cache keeps this state: free the form again.
    window.addEventListener("pageshow", function () { sent = false; });
    form.addEventListener("change", function (event) {
      var field = event.target;
      if (!field || field.form !== form || !field.name) {
        return;
      }
      window.clearTimeout(timer);
      if (field.tagName === "INPUT" && field.type !== "date" && field.type !== "checkbox") {
        // A text box: change comes when it is left or Enter is pressed.
        send();
        return;
      }
      // A select changes at every arrow key, some browsers change a date at every digit of the year (0002, 0020, ...) and several accounts are ticked
      // one after the other: wait until the changing stops, and give the focus back to the control after the reload.
      remember(field);
      timer = window.setTimeout(send, field.type === "date" ? 800 : 500);
    });
    Array.prototype.forEach.call(form.querySelectorAll("button[type=submit]"), function (button) { button.hidden = true; });
    // The button is gone, so say before the form what happens instead (WCAG 3.2.2); without the script the line stays hidden and the button is there.
    var live = form.previousElementSibling;
    if (live && live.classList.contains("filter-live")) {
      live.hidden = false;
    }
    restore();
  }

  // Tabs of a group (issue #723): the row scrolls inside itself at phone width and opens at its start; bring the current tab to the middle. Without the
  // script the row simply opens at its start. Only the row moves, never the page.
  function tabs(row) {
    var tab = row.querySelector("[aria-current=page]");
    if (tab) {
      row.scrollLeft += tab.getBoundingClientRect().left - row.getBoundingClientRect().left - (row.clientWidth - tab.offsetWidth) / 2;
    }
  }

  // An old link to a section of /settings (a bookmark, a notification already sent): the address of /settings answers with the first Settings page and the browser keeps the
  // fragment, so the tabs name where that section lives now (data-moved-<section>, written by the server, issue #730). Without the script the first page opens.
  function movedSection() {
    var row = document.querySelector(".tabs[data-moved-bank]");
    var section = window.location.hash.slice(1);
    if (!row || !/^[a-z-]+$/.test(section)) {
      return;
    }
    var target = row.getAttribute("data-moved-" + section);
    if (target && new URL(target, window.location.href).pathname !== window.location.pathname) {
      window.location.replace(target);
    }
  }

  if (document.querySelector("table.inbox-table") || document.querySelector("section.one")) {
    inbox();
  }
  // To do, the card (issue #725): after an answer the page comes back with the next transaction (its address has `at`); the heading takes the focus so a
  // screen reader hears it, without scrolling. The line of keys is on the page hidden; with the script it is shown (a stylesheet hides it on a phone).
  if (document.querySelector("section.one")) {
    var keys = document.querySelector(".one-keys");
    if (keys) {
      keys.hidden = false;
    }
    var current = document.getElementById("current");
    if (current && /[?&]at=/.test(window.location.search)) {
      current.focus({ preventScroll: true });
    }
  }
  // The category of a row of the transactions list opens one dialog for the whole page: it is given the row's name, amount and address, the current category is
  // marked, and the categories that do not fit the scope of its account are hidden. The form posts and the page comes back at the same row. Without the script (or
  // without <dialog>) the category is a link to the page of the transaction, where it is changed the same way.
  function pickCategory(dialog) {
    if (typeof dialog.showModal !== "function") {
      return;
    }
    var form = dialog.querySelector("form[method=post]");

    function part(name) {
      return dialog.querySelector("[data-pick=" + name + "]");
    }

    function open(chip) {
      var row = chip.closest("tr");
      var category = chip.getAttribute("data-category");
      var scope = chip.getAttribute("data-scope");
      form.action = new URL(chip.href).pathname + "/category";
      part("who").textContent = row.querySelector(".who-link").textContent.trim();
      part("amount").textContent = row.querySelector(".col-amount").textContent.trim();
      part("open").href = row.querySelector(".who-link").href;
      var beside = row.nextElementSibling || row.previousElementSibling;
      form.elements.near.value = beside ? beside.querySelector(".who-link").id.replace("row-", "") : "";
      part("all").hidden = !category;
      part("all").href = "/transactions?category=" + category;
      Array.prototype.forEach.call(form.querySelectorAll("button.pill"), function (pill) {
        var only = pill.getAttribute("data-scope");
        pill.hidden = Boolean(only && scope && only !== scope);
        if (category && pill.value === category) {
          pill.setAttribute("aria-current", "true");
        } else {
          pill.removeAttribute("aria-current");
        }
      });
      dialog.showModal();
    }

    Array.prototype.forEach.call(document.querySelectorAll(".transactions-table a.tag[href][data-category]"), function (chip) {
      chip.setAttribute("aria-haspopup", "dialog");
      chip.addEventListener("click", function (event) {
        // A new tab or window (a modifier key) stays what the browser makes of it.
        if (event.ctrlKey || event.metaKey || event.shiftKey || event.altKey) {
          return;
        }
        event.preventDefault();
        open(chip);
      });
    });
    // A tap beside the dialog closes it, as Escape and its own button do.
    dialog.addEventListener("click", function (event) {
      if (event.target === dialog) {
        dialog.close();
      }
    });
  }

  Array.prototype.forEach.call(document.querySelectorAll("dialog.pick-category"), pickCategory);
  movedSection();
  Array.prototype.forEach.call(document.querySelectorAll(".tabs"), tabs);
  Array.prototype.forEach.call(document.querySelectorAll("form.filter-form:not([data-submit=button])"), filterForm);
  Array.prototype.forEach.call(document.querySelectorAll("figure.line-chart"), lineChart);
  Array.prototype.forEach.call(document.querySelectorAll("#months ol.month-chart"), bars);
})();
