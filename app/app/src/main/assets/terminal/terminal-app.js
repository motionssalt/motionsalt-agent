/* Glue between xterm.js and the Android app (window.Android is the @JavascriptInterface bridge). */
(function () {
  var A = window.Android || { onInput() {}, onResize() {}, onLink() {}, onModes() {}, onSignIn() {}, onReady() {} };
  var THEMES = {
    dark: { background: "#0A0E14", foreground: "#E7ECF3", cursor: "#28C3B9", selectionBackground: "#2B4A57" },
    light: { background: "#FAFBFD", foreground: "#14202E", cursor: "#0E7C75", selectionBackground: "#BFE3E0" }
  };
  var container = document.getElementById("t");
  var term = new Terminal({
    scrollback: 20000, fontSize: 13, cursorBlink: true, allowProposedApi: true,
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

  window.msaTerm = {
    write: function (b64) {
      var bin = atob(b64), u = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
      term.write(u);
    },
    reset: function () { term.reset(); },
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
