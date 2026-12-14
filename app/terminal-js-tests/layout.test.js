// Run: node app/terminal-js-tests/layout.test.js
const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const dir = path.resolve(__dirname, "../app/src/main/assets/terminal");
const html = fs.readFileSync(path.join(dir, "terminal.html"), "utf8");
const appJs = fs.readFileSync(path.join(dir, "terminal-app.js"), "utf8");

let passed = 0;
function check(name, fn) {
  fn();
  passed++;
  console.log("ok  " + name);
}

check("terminal.html locks root viewport and sizes .xterm to 100%", () => {
  assert(html.includes("position:fixed;inset:0;width:100%;height:100%"));
  assert(html.includes(".xterm{width:100%;height:100%}"));
  assert(html.includes(".xterm .xterm-viewport{overflow-y:hidden!important;background:transparent!important}"));
});

check("terminal-app.js defers onReady until container has real size, syncs html/body/#t theme, and scrolls on touch", () => {
  let resizeCb = null;
  const readyCalls = [];
  const resizeCalls = [];
  const scrolled = [];
  const refreshed = [];
  const listeners = {};
  const container = {
    clientWidth: 0,
    clientHeight: 0,
    style: { background: "" },
    addEventListener(ev, fn) { listeners[ev] = fn; },
    querySelector() { return { clientHeight: 400 }; },
  };
  const doc = {
    documentElement: { style: { background: "" } },
    body: { style: { background: "" } },
    fonts: { ready: Promise.resolve() },
    getElementById(id) { return id === "t" ? container : null; },
  };
  const win = {
    Android: {
      onReady(c, r) { readyCalls.push([c, r]); },
      onResize(c, r) { resizeCalls.push([c, r]); },
      onInput() {},
      onLink() {},
      onModes() {},
      onSignIn() {},
    },
    document: doc,
    MsaLinks: { findLinks() { return []; }, signInLinks() { return []; } },
    ResizeObserver: class {
      constructor(cb) { resizeCb = cb; }
      observe() {}
    },
    FitAddon: {
      FitAddon: class {
        fit() {
          fakeTerm.cols = Math.max(10, Math.floor(container.clientWidth / 8));
          fakeTerm.rows = Math.max(1, Math.floor(container.clientHeight / 16));
        }
      },
    },
    addEventListener() {},
    requestAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
  };
  const fakeTerm = {
    cols: 80,
    rows: 24,
    modes: { applicationCursorKeysMode: false, bracketedPasteMode: false },
    buffer: { active: { length: 0, getLine() { return null; } } },
    options: {},
    loadAddon() {},
    open() {},
    registerLinkProvider() {},
    onData() {},
    onResize() {},
    onWriteParsed() {},
    refresh(a, b) { refreshed.push([a, b]); },
    scrollLines(n) { scrolled.push(n); },
    focus() {},
    scrollToBottom() {},
    getSelection() { return ""; },
  };
  win.Terminal = function () { return fakeTerm; };
  win.window = win;

  vm.runInNewContext(appJs, win);

  // Must NOT report 1-row ready while container is 0x0.
  assert.strictEqual(readyCalls.length, 0);

  // After Android layout measures container -> ResizeObserver fires with real dimensions.
  container.clientWidth = 400;
  container.clientHeight = 768;
  resizeCb();
  assert.deepStrictEqual(readyCalls, [[50, 48]]);

  // Switching to light theme updates html, body, AND #t backgrounds.
  win.msaTerm.setDark(false);
  assert.strictEqual(doc.documentElement.style.background, "#FAFBFD");
  assert.strictEqual(doc.body.style.background, "#FAFBFD");
  assert.strictEqual(container.style.background, "#FAFBFD");
  assert(refreshed.length >= 1);

  // Touch drag scrolls xterm lines cleanly.
  listeners.touchstart({ touches: [{ clientY: 300 }] });
  listeners.touchmove({ touches: [{ clientY: 200 }] });
  listeners.touchend();
  assert(scrolled.some((n) => n > 0), "expected positive scrollLines delta");
});

console.log(passed + " passed");
