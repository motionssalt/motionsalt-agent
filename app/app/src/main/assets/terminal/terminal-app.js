/* Glue between xterm.js and the Android app (window.Android is the @JavascriptInterface bridge). */
(function () {
  var A = window.Android || {
    onInput() {}, onResize() {}, onLink() {}, onModes() {}, onSignIn() {},
    onReady() {}, onScrollState() {}, onNotify() {}
  };
  var THEMES = {
    dark: {
      background: "#0A0E14", foreground: "#E7ECF3", cursor: "#28C3B9", cursorAccent: "#0A0E14",
      selectionBackground: "#2B4A57",
      black: "#768399", red: "#F97066", green: "#47CD89", yellow: "#FDB022",
      blue: "#75B4FF", magenta: "#E478FA", cyan: "#36D1DC", white: "#D0D7E2",
      brightBlack: "#8896AA", brightRed: "#FDA29B", brightGreen: "#75E0A7", brightYellow: "#FEC84B",
      brightBlue: "#A1CCFF", brightMagenta: "#EEAAFD", brightCyan: "#67E3F0", brightWhite: "#F5F8FC"
    },
    light: {
      background: "#FAFBFD", foreground: "#14202E", cursor: "#0E7C75", cursorAccent: "#FAFBFD",
      selectionBackground: "#BFE3E0",
      black: "#14202E", red: "#B42318", green: "#067647", yellow: "#8A5300",
      blue: "#175CD3", magenta: "#86198F", cyan: "#0B6E7D", white: "#475467",
      brightBlack: "#5B6472", brightRed: "#912018", brightGreen: "#05603A", brightYellow: "#7A4800",
      brightBlue: "#1849A9", brightMagenta: "#701A75", brightCyan: "#095C6A", brightWhite: "#344054"
    }
  };
  var currentDark = true;
  var container = document.getElementById("t");
  var term = new Terminal({
    scrollback: 50000, fontSize: 13, cursorBlink: true, allowProposedApi: true,
    minimumContrastRatio: 4.5,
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

  // A6: forward OSC 9, OSC 777 desktop notifications and BEL to Android.
  if (term.parser && typeof term.parser.registerOscHandler === "function") {
    try {
      term.parser.registerOscHandler(9, function (data) {
        var txt = String(data || "").trim();
        if (txt && typeof A.onNotify === "function") A.onNotify("", txt);
        return true;
      });
      term.parser.registerOscHandler(777, function (data) {
        var parts = String(data || "").split(";");
        if (parts[0] === "notify" && typeof A.onNotify === "function") {
          A.onNotify((parts[1] || "").trim(), parts.slice(2).join(";").trim());
        }
        return true;
      });
      // A8: respond to OSC 11 background query so TUIs (OpenCode / agy) detect live light/dark background.
      term.parser.registerOscHandler(11, function (data) {
        if (String(data || "").trim() === "?") {
          var bg = currentDark ? "rgb:0a0a/0e0e/1414" : "rgb:fafa/fbfb/fdfd";
          A.onInput("\x1b]11;" + bg + "\x1b\\");
          return true;
        }
        return false;
      });
      term.parser.registerOscHandler(10, function (data) {
        if (String(data || "").trim() === "?") {
          var fg = currentDark ? "rgb:e7e7/ecec/f3f3" : "rgb:1414/2020/2e2e";
          A.onInput("\x1b]10;" + fg + "\x1b\\");
          return true;
        }
        return false;
      });
    } catch (e) {}
  }
  if (typeof term.onBell === "function") {
    term.onBell(function () {
      if (typeof A.onNotify === "function") A.onNotify("bell", "");
    });
  }

  function isAlternateBuffer() {
    var b = term.buffer && term.buffer.active;
    return !!(b && b.type === "alternate");
  }
  function getScrollInfo() {
    var b = (term.buffer && term.buffer.active) || {};
    var baseY = typeof b.baseY === "number" ? b.baseY : 0;
    var viewportY = typeof b.viewportY === "number" ? b.viewportY : 0;
    var alt = b.type === "alternate";
    var atBottom = alt ? true : (viewportY >= baseY);
    return { alt: alt, baseY: baseY, viewportY: viewportY, atBottom: atBottom };
  }
  var lastScrollSig = "";
  function emitScrollState() {
    if (typeof A.onScrollState !== "function") return;
    var s = getScrollInfo();
    var sig = (s.alt ? 1 : 0) + "," + (s.atBottom ? 1 : 0) + "," + s.baseY + "," + s.viewportY;
    if (sig !== lastScrollSig) {
      lastScrollSig = sig;
      A.onScrollState(s.alt, s.atBottom, s.baseY, s.viewportY);
    }
  }
  if (typeof term.onScroll === "function") {
    term.onScroll(emitScrollState);
  }
  if (term.buffer && typeof term.buffer.onBufferChange === "function") {
    term.buffer.onBufferChange(emitScrollState);
  }

  term.onData(function (d) { A.onInput(d); });
  term.onResize(function (s) { A.onResize(s.cols, s.rows); });
  var lastModes = "", scanTimer = null, lastSignIn = "";
  term.onWriteParsed(function () {
    var m = (term.modes.applicationCursorKeysMode ? 1 : 0) + "," + (term.modes.bracketedPasteMode ? 1 : 0);
    if (m !== lastModes) { lastModes = m; A.onModes(term.modes.applicationCursorKeysMode, term.modes.bracketedPasteMode); }
    emitScrollState();
    if (scanTimer) clearTimeout(scanTimer);
    scanTimer = setTimeout(function () {
      var urls = MsaLinks.signInLinks(allLinks());
      var key = urls.join("\n");
      if (key !== lastSignIn) { lastSignIn = key; A.onSignIn(JSON.stringify(urls)); }
    }, 300);
  });

  // A4: Mobile touch-swipe scroll handler working in BOTH normal scrollback and alternate-screen TUIs.
  // - Normal buffer: scrolls xterm local scrollback (with momentum).
  // - Alternate screen (agy / OpenCode / tmux mouse mode): sends SGR wheel escapes when mouse tracking
  //   is active, or arrow/PageUp/PageDown keys when mouse tracking is off.
  var touchY = null, touchAccum = 0, lastTouchTs = 0, velocityPxPerMs = 0, momentumTimer = null;
  function stopMomentum() {
    if (momentumTimer !== null) {
      clearTimeout(momentumTimer);
      momentumTimer = null;
    }
  }
  function rowHeightPx() {
    var r = container.querySelector(".xterm-rows");
    return (r && term.rows > 0 && r.clientHeight > 0) ? (r.clientHeight / term.rows) : 16;
  }
  function sendWheel(lines) {
    if (!lines) return;
    var count = Math.min(8, Math.abs(lines));
    var up = lines < 0;
    var col = Math.max(1, Math.floor((term.cols || 80) / 2));
    var row = Math.max(1, Math.floor((term.rows || 24) / 2));
    var mouseMode = (term.modes && term.modes.mouseTrackingMode) || "none";
    var seq = "";
    if (mouseMode !== "none") {
      var btn = up ? 64 : 65;
      for (var i = 0; i < count; i++) {
        seq += "\x1b[<" + btn + ";" + col + ";" + row + "M";
      }
    } else {
      var key = up ? "\x1b[A" : "\x1b[B";
      for (var j = 0; j < Math.min(5, count); j++) seq += key;
    }
    A.onInput(seq);
  }
  function applyScrollDelta(lines) {
    if (!lines) return;
    if (isAlternateBuffer()) {
      sendWheel(lines);
    } else {
      term.scrollLines(lines);
      emitScrollState();
    }
  }
  function startMomentum(vPxPerMs) {
    stopMomentum();
    if (isAlternateBuffer()) return; // don't fling wheel events after finger lift in TUIs
    var v = vPxPerMs;
    var stepPx = rowHeightPx();
    var accum = 0;
    function tick() {
      if (Math.abs(v) < 0.08) { momentumTimer = null; return; }
      accum += v * 16;
      var lines = (accum / stepPx) | 0;
      if (lines !== 0) {
        accum -= lines * stepPx;
        term.scrollLines(lines);
        emitScrollState();
      }
      v *= 0.88;
      momentumTimer = setTimeout(tick, 16);
    }
    momentumTimer = setTimeout(tick, 16);
  }
  container.addEventListener("touchstart", function (e) {
    stopMomentum();
    if (e.touches && e.touches.length === 1) {
      touchY = e.touches[0].clientY;
      touchAccum = 0;
      velocityPxPerMs = 0;
      lastTouchTs = Date.now();
    } else {
      touchY = null;
    }
  }, { passive: true });
  container.addEventListener("touchmove", function (e) {
    if (touchY === null || !e.touches || e.touches.length !== 1) return;
    var now = Date.now();
    var y = e.touches[0].clientY;
    var dy = touchY - y; // finger swiping down -> dy < 0 -> scroll UP into history
    var dt = Math.max(1, now - lastTouchTs);
    velocityPxPerMs = 0.6 * (dy / dt) + 0.4 * velocityPxPerMs;
    lastTouchTs = now;
    touchY = y;
    touchAccum += dy;
    var step = rowHeightPx();
    var lines = (touchAccum / step) | 0;
    if (lines !== 0) {
      touchAccum -= lines * step;
      applyScrollDelta(lines);
    }
  }, { passive: true });
  container.addEventListener("touchend", function () {
    var v = velocityPxPerMs;
    touchY = null;
    touchAccum = 0;
    velocityPxPerMs = 0;
    if (Math.abs(v) > 0.35) startMomentum(v);
  }, { passive: true });

  var readyFired = false;
  function hasRealBounds() {
    return container && container.clientWidth >= 32 && container.clientHeight >= 32;
  }
  function notifyReady() {
    if (readyFired) return;
    readyFired = true;
    A.onReady(term.cols, term.rows);
    emitScrollState();
  }
  function refit() {
    if (!hasRealBounds()) return false;
    try {
      fit.fit();
      A.onResize(term.cols, term.rows);
      notifyReady();
      emitScrollState();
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
    reset: function () { writeQueue = []; term.reset(); emitScrollState(); },
    fit: refit,
    focus: function () { term.focus(); },
    setDark: function (d) {
      currentDark = !!d;
      var t = currentDark ? THEMES.dark : THEMES.light;
      term.options.theme = t;
      term.options.minimumContrastRatio = 4.5;
      document.documentElement.style.background = t.background;
      document.body.style.background = t.background;
      container.style.background = t.background;
      try { term.refresh(0, Math.max(0, term.rows - 1)); } catch (e) {}
    },
    getTheme: function () {
      return currentDark ? THEMES.dark : THEMES.light;
    },
    setFontSize: function (n) {
      term.options.fontSize = n;
      refit();
    },
    toBottom: function () { term.scrollToBottom(); emitScrollState(); },
    scrollByLines: applyScrollDelta,
    isAlternate: isAlternateBuffer,
    scrollState: function () { return JSON.stringify(getScrollInfo()); },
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
