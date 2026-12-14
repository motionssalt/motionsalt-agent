/* Glue between xterm.js and the Android app (window.Android is the @JavascriptInterface bridge). */
(function () {
  var A = window.Android || { onInput() {}, onResize() {}, onLink() {}, onModes() {}, onSignIn() {}, onReady() {} };
  var THEMES = {
    dark: { background: "#0A0E14", foreground: "#E7ECF3", cursor: "#28C3B9", selectionBackground: "#2B4A57" },
    light: { background: "#FAFBFD", foreground: "#14202E", cursor: "#0E7C75", selectionBackground: "#BFE3E0" }
  };
  var term = new Terminal({
    scrollback: 20000, fontSize: 13, cursorBlink: true, allowProposedApi: true,
    fontFamily: '"Roboto Mono","DejaVu Sans Mono",monospace', theme: THEMES.dark,
    linkHandler: { allowNonHttpProtocols: false, activate: function (e, uri) { A.onLink(uri); } }
  });
  var fit = new FitAddon.FitAddon();
  term.loadAddon(fit);
  term.open(document.getElementById("t"));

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

  function refit() { try { fit.fit(); A.onResize(term.cols, term.rows); } catch (e) {} }
  new ResizeObserver(refit).observe(document.getElementById("t"));

  window.msaTerm = {
    write: function (b64) {
      var bin = atob(b64), u = new Uint8Array(bin.length);
      for (var i = 0; i < bin.length; i++) u[i] = bin.charCodeAt(i);
      term.write(u);
    },
    reset: function () { term.reset(); },
    fit: refit,
    focus: function () { term.focus(); },
    setDark: function (d) { var t = d ? THEMES.dark : THEMES.light; term.options.theme = t; document.body.style.background = t.background; },
    setFontSize: function (n) { term.options.fontSize = n; refit(); },
    toBottom: function () { term.scrollToBottom(); },
    selection: function () { return term.getSelection(); },
    links: function () { return JSON.stringify(allLinks().map(function (l) { return l.url; })); },
    size: function () { return term.cols + "x" + term.rows; }
  };
  refit();
  A.onReady(term.cols, term.rows);
})();
