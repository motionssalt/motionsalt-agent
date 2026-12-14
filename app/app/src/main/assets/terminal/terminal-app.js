/* Glue between xterm.js and the Android app (window.Android is the @JavascriptInterface bridge). */
(function () {
  var A = window.Android || { onInput() {}, onResize() {}, onLink() {}, onModes() {}, onSignIn() {}, onReady() {} };
  var THEMES = {
    dark: { background: "#0A0E14", foreground: "#E7ECF3", cursor: "#28C3B9", selectionBackground: "#2B4A57" },
    light: { background: "#FAFBFD", foreground: "#14202E", cursor: "#0E7C75", selectionBackground: "#BFE3E0" }
  };
  var container = document.getElementById("t");
  var term = new Terminal({
    scrollback: 50000, fontSize: 13, cursorBlink: true, allowProposedApi: true,
    fontFamily: '"Roboto Mono","DejaVu Sans Mono",monospace', theme: THEMES.dark,
    linkHandler: { allowNonHttpProtocols: false, activate: function (e, uri) { A.onLink(uri); } }
  });
  var fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(container);

  function rowsOf(buf) {
    var rows = [];
    for (var i = 0; i < buf.length; i++) {
      var l = buf.getLine(i);
      rows.push({ text: l ? l.translateToString(true) : "", wrapped: !!(l && l.isWrapped) });
    }
    return rows;
  }
  function allLinks() { return MsaLinks.findLinks(rowsOf(term.buffer.active), term.cols); }

  // tappable links (including URLs that wrap over several rows)
  term.registerLinkProvider({
    provideLinks: function (y, cb) {
      var res = allLinks().filter(function (l) { return l.start.row + 1 <= y && l.end.row + 1 >= y; }).map(function (l) {
        return {
          text: l.url,
          range: { start: { x: l.start.col + 1, y: l.start.row + 1 }, end: { x: Math.max(1, l.end.col), y: l.end.row + 1 } },
          activate: function () { A.onLink(l.url); }
        };
      });
      cb(res.length ? res : undefined);
    }
  });

  term.onData(function (d) { A.onInput(d); });
  term.onResize(function (s) { A.onResize(s.cols, s.rows); });

  var lastModes = "", scanTimer = null, lastSignIn = "";
  term.onWriteParsed(function () {
    var m = (term.modes.applicationCursorKeysMode ? 1 : 0) + "," + (term.modes.bracketedPasteMode ? 1 : 0);
    if (m !== lastModes) { lastModes = m; A.onModes(term.modes.applicationCursorKeysMode, term.modes.bracketedPasteMode); }
    if (scanTimer) clearTimeout(scanTimer);
    scanTimer = setTimeout(function () {
      var urls = MsaLinks.signInLinks(allLinks());
      var key = urls.join("\n");
      if (key !== lastSignIn) { lastSignIn = key; A.onSignIn(JSON.stringify(urls)); }
    }, 300);
  });

  // Mobile touch-swipe scrollback (xterm 6 uses mouse-wheel/drag scrollbar; translate finger swipes cleanly).
  var touchY = null, touchAccum = 0;
  function rowHeightPx() {
    var r = container.querySelector(".xterm-rows");
    return (r && term.rows > 0 && r.clientHeight > 0) ? (r.clientHeight / term.rows) : 16;
  }
  container.addEventListener("touchstart", function (e) {
    if (e.touches && e.touches.length === 1) {
      touchY = e.touches[0].clientY;
      touchAccum = 0;
    } else {
      touchY = null;
    }
  }, { passive: true });
  container.addEventListener("touchmove", function (e) {
    if (touchY === null || !e.touches || e.touches.length !== 1) return;
    var y = e.touches[0].clientY;
    var dy = touchY - y;
    touchY = y;
    touchAccum += dy;
    var step = rowHeightPx();
    var lines = (touchAccum / step) | 0;
    if (lines !== 0) {
      touchAccum -= lines * step;
      term.scrollLines(lines);
    }
  }, { passive: true });
  container.addEventListener("touchend", function () { touchY = null; touchAccum = 0; }, { passive: true });

  var readyFired = false;
  function hasRealBounds() {
    return container && container.clientWidth >= 32 && container.clientHeight >= 32;
  }
  function notifyReady() {
    if (readyFired) return;
    readyFired = true;
    A.onReady(term.cols, term.rows);
  }
  function refit() {
    if (!hasRealBounds()) return false;
    try {
      fit.fit();
      A.onResize(term.cols, term.rows);
      notifyReady();
      return true;
    } catch (e) {
      return false;
    }
  }

  new ResizeObserver(function () { refit(); }).observe(container);
  window.addEventListener("resize", refit);
  if (document.fonts && document.fonts.ready) {
    document.fonts.ready.then(refit);
  }

  var writeQueue = [], writeTimer = null;
  function flushWrites() {
    writeTimer = null;
    if (!writeQueue.length) return;
    var total = 0;
    for (var i = 0; i < writeQueue.length; i++) total += writeQueue[i].length;
    var merged = new Uint8Array(total), pos = 0;
    for (var j = 0; j < writeQueue.length; j++) {
      merged.set(writeQueue[j], pos);
      pos += writeQueue[j].length;
    }
    writeQueue = [];
    term.write(merged);
  }
  function scheduleFlush() {
    if (writeTimer !== null) return;
    if (typeof requestAnimationFrame === "function") {
      writeTimer = requestAnimationFrame(flushWrites);
    } else {
      writeTimer = setTimeout(flushWrites, 16);
    }
  }

  var searchState = { query: "", matches: [], idx: -1 };
  function findMatches(query) {
    var q = (query || "").toLowerCase();
    var out = [];
    if (!q) return out;
    var buf = term.buffer.active;
    for (var r = 0; r < buf.length; r++) {
      var line = buf.getLine(r);
      var txt = line ? line.translateToString(true) : "";
      var lower = txt.toLowerCase();
      var from = 0;
      while (true) {
        var c = lower.indexOf(q, from);
        if (c < 0) break;
        out.push({ row: r, col: c, len: q.length });
        from = c + Math.max(1, q.length);
      }
    }
    return out;
  }

  window.msaTerm = {
    write: function (b64) {
      var bin = atob(b64), u = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
      writeQueue.push(u);
      scheduleFlush();
    },
    flushNow: flushWrites,
    reset: function () { writeQueue = []; term.reset(); },
    fit: refit,
    focus: function () { term.focus(); },
    setDark: function (d) {
      var t = d ? THEMES.dark : THEMES.light;
      term.options.theme = t;
      document.documentElement.style.background = t.background;
      document.body.style.background = t.background;
      container.style.background = t.background;
      try { term.refresh(0, Math.max(0, term.rows - 1)); } catch (e) {}
    },
    setFontSize: function (n) {
      term.options.fontSize = n;
      refit();
    },
    toBottom: function () { term.scrollToBottom(); },
    selection: function () { return term.getSelection(); },
    search: function (query, dir) {
      var q = (query || "").trim();
      if (!q) {
        searchState = { query: "", matches: [], idx: -1 };
        try { term.clearSelection(); } catch (e) {}
        return JSON.stringify({ total: 0, index: 0 });
      }
      if (q !== searchState.query) {
        searchState.query = q;
        searchState.matches = findMatches(q);
        searchState.idx = searchState.matches.length ? (searchState.matches.length - 1) : -1;
      } else if (searchState.matches.length) {
        var step = (dir === -1) ? -1 : 1;
        searchState.idx = (searchState.idx + step + searchState.matches.length) % searchState.matches.length;
      }
      if (!searchState.matches.length) {
        try { term.clearSelection(); } catch (e) {}
        return JSON.stringify({ total: 0, index: 0 });
      }
      var m = searchState.matches[searchState.idx];
      try {
        term.scrollToLine(Math.max(0, m.row - 3));
        term.select(m.col, m.row, m.len);
      } catch (e) {}
      return JSON.stringify({ total: searchState.matches.length, index: searchState.idx + 1 });
    },
    clearSearch: function () {
      searchState = { query: "", matches: [], idx: -1 };
      try { term.clearSelection(); } catch (e) {}
    },
    links: function () { return JSON.stringify(allLinks().map(function (l) { return l.url; })); },
    size: function () { return term.cols + "x" + term.rows; }
  };

  if (!refit()) {
    requestAnimationFrame(function () { refit(); });
    setTimeout(function () {
      if (!readyFired) {
        try { fit.fit(); } catch (e) {}
        notifyReady();
      }
    }, 350);
  }
})();
