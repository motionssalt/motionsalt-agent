// Run: node app/terminal-js-tests/search_coalesce.test.js
const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const appJs = fs.readFileSync(path.resolve(__dirname, "../app/src/main/assets/terminal/terminal-app.js"), "utf8");

let passed = 0;
function check(name, fn) {
  fn();
  passed++;
  console.log("ok  " + name);
}

check("terminal-app.js coalesces writes per animation frame and searches buffer locally", () => {
  const rafQueue = [];
  const written = [];
  const selected = [];
  const scrolledLines = [];
  const lines = [
    { translateToString: () => "alpha beta", isWrapped: false },
    { translateToString: () => "gamma ERROR delta", isWrapped: false },
    { translateToString: () => "error again", isWrapped: false },
  ];
  const container = {
    clientWidth: 400,
    clientHeight: 800,
    style: { background: "" },
    addEventListener() {},
    querySelector() { return { clientHeight: 400 }; },
  };
  let termOpts = null;
  const fakeTerm = {
    cols: 50,
    rows: 48,
    modes: { applicationCursorKeysMode: false, bracketedPasteMode: true },
    buffer: {
      active: {
        length: lines.length,
        getLine(i) { return lines[i]; },
      },
    },
    options: {},
    loadAddon() {},
    open() {},
    registerLinkProvider() {},
    onData() {},
    onResize() {},
    onWriteParsed() {},
    write(u) { written.push(Buffer.from(u).toString("utf8")); },
    scrollToLine(r) { scrolledLines.push(r); },
    select(c, r, l) { selected.push([c, r, l]); },
    clearSelection() {},
    getSelection() { return ""; },
  };
  const win = {
    Android: { onReady() {}, onResize() {}, onInput() {}, onLink() {}, onModes() {}, onSignIn() {} },
    document: {
      documentElement: { style: { background: "" } },
      body: { style: { background: "" } },
      fonts: { ready: Promise.resolve() },
      getElementById(id) { return id === "t" ? container : null; },
    },
    MsaLinks: { findLinks() { return []; }, signInLinks() { return []; } },
    ResizeObserver: class { constructor() {} observe() {} },
    FitAddon: { FitAddon: class { fit() {} } },
    addEventListener() {},
    requestAnimationFrame(cb) { rafQueue.push(cb); return rafQueue.length; },
    setTimeout() { return 1; },
    clearTimeout() {},
    atob(s) { return Buffer.from(s, "base64").toString("binary"); },
    Terminal: function (opts) { termOpts = opts; return fakeTerm; },
  };
  win.window = win;

  vm.runInNewContext(appJs, win);

  assert.strictEqual(termOpts.scrollback, 50000);

  // Coalesce 2 writes into 1 RAF flush
  win.msaTerm.write(Buffer.from("hello ").toString("base64"));
  win.msaTerm.write(Buffer.from("world").toString("base64"));
  assert.strictEqual(written.length, 0);
  assert.strictEqual(rafQueue.length, 1);
  rafQueue.shift()();
  assert.deepStrictEqual(written, ["hello world"]);

  // Local search cycles matches with zero network
  const r1 = JSON.parse(win.msaTerm.search("error", 1));
  assert.deepStrictEqual(r1, { total: 2, index: 2 });
  const r2 = JSON.parse(win.msaTerm.search("error", -1));
  assert.deepStrictEqual(r2, { total: 2, index: 1 });
  assert.deepStrictEqual(selected, [[0, 2, 5], [6, 1, 5]]);
});

console.log(passed + " passed");
