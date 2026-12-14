// Regression tests for Part A terminal JS fixes (A4 alt-screen scroll, A6 OSC notify, A8 full ANSI contrast palette).
const assert = require("assert");
const fs = require("fs");
const path = require("path");
const vm = require("vm");

const dir = path.resolve(__dirname, "../app/src/main/assets/terminal");
const appJs = fs.readFileSync(path.join(dir, "terminal-app.js"), "utf8");

function makeHarness({ alt = false, mouseTrackingMode = "sgr" } = {}) {
  const inputs = [];
  const scrolled = [];
  const scrollEvents = [];
  const notifies = [];
  const oscHandlers = {};
  let bellHandler = null;
  const listeners = {};
  const container = {
    clientWidth: 400,
    clientHeight: 640,
    style: { background: "" },
    addEventListener(ev, fn) { listeners[ev] = fn; },
    querySelector() { return { clientHeight: 640 }; },
  };
  const doc = {
    documentElement: { style: { background: "" } },
    body: { style: { background: "" } },
    fonts: { ready: Promise.resolve() },
    getElementById(id) { return id === "t" ? container : null; },
  };
  const buf = {
    type: alt ? "alternate" : "normal",
    baseY: alt ? 0 : 120,
    viewportY: alt ? 0 : 120,
    length: alt ? 40 : 160,
    getLine() { return null; },
  };
  const fakeTerm = {
    cols: 50,
    rows: 40,
    modes: { applicationCursorKeysMode: false, bracketedPasteMode: false, mouseTrackingMode },
    buffer: { active: buf, onBufferChange() {} },
    options: {},
    parser: {
      registerOscHandler(code, fn) { oscHandlers[code] = fn; },
    },
    loadAddon() {},
    open() {},
    registerLinkProvider() {},
    onData() {},
    onResize() {},
    onWriteParsed() {},
    onBell(fn) { bellHandler = fn; },
    onScroll() {},
    refresh() {},
    scrollLines(n) { scrolled.push(n); buf.viewportY = Math.max(0, Math.min(buf.baseY, buf.viewportY + n)); },
    focus() {},
    scrollToBottom() { buf.viewportY = buf.baseY; },
    getSelection() { return ""; },
  };
  const win = {
    Android: {
      onReady() {}, onResize() {}, onLink() {}, onModes() {}, onSignIn() {},
      onInput(d) { inputs.push(d); },
      onScrollState(a, b, c, d) { scrollEvents.push({ alt: a, atBottom: b, baseY: c, viewportY: d }); },
      onNotify(t, b) { notifies.push({ title: t, body: b }); },
    },
    document: doc,
    MsaLinks: { findLinks() { return []; }, signInLinks() { return []; } },
    ResizeObserver: class { constructor() {} observe() {} },
    FitAddon: { FitAddon: class { fit() {} } },
    addEventListener() {},
    requestAnimationFrame() {},
    setTimeout() { return 1; },
    clearTimeout() {},
  };
  win.Terminal = function () { return fakeTerm; };
  win.window = win;
  vm.runInNewContext(appJs, win);
  return { win, listeners, inputs, scrolled, scrollEvents, notifies, oscHandlers, triggerBell: () => bellHandler && bellHandler() };
}

function lum(hex) {
  const h = hex.replace("#", "");
  const rgb = [0, 2, 4].map((i) => parseInt(h.slice(i, i + 2), 16) / 255)
    .map((c) => (c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4)));
  return 0.2126 * rgb[0] + 0.7152 * rgb[1] + 0.0722 * rgb[2];
}
function contrast(a, b) {
  const [l1, l2] = [lum(a), lum(b)].sort((x, y) => y - x);
  return (l1 + 0.05) / (l2 + 0.05);
}

let passed = 0;
function check(name, fn) { fn(); passed++; console.log("ok  " + name); }

check("A4: alternate screen touch swipe emits SGR mouse wheel sequences when mouse tracking is on", () => {
  const h = makeHarness({ alt: true, mouseTrackingMode: "sgr" });
  // Swipe finger down (clientY 200 -> 300) = scroll UP into history
  h.listeners.touchstart({ touches: [{ clientY: 200 }] });
  h.listeners.touchmove({ touches: [{ clientY: 300 }] });
  h.listeners.touchend();
  assert(h.inputs.some((s) => s.includes("\x1b[<64;")), "expected SGR wheel-up sequence");
  // Swipe finger up = scroll DOWN
  h.listeners.touchstart({ touches: [{ clientY: 300 }] });
  h.listeners.touchmove({ touches: [{ clientY: 200 }] });
  h.listeners.touchend();
  assert(h.inputs.some((s) => s.includes("\x1b[<65;")), "expected SGR wheel-down sequence");
  assert.strictEqual(h.scrolled.length, 0, "must not call no-op scrollLines in alt screen");
});

check("A4: alternate screen falls back to arrow keys when mouse tracking is off", () => {
  const h = makeHarness({ alt: true, mouseTrackingMode: "none" });
  h.listeners.touchstart({ touches: [{ clientY: 200 }] });
  h.listeners.touchmove({ touches: [{ clientY: 300 }] });
  h.listeners.touchend();
  assert(h.inputs.some((s) => s.includes("\x1b[A")), "expected Up arrow fallback");
});

check("A4: normal buffer scrolls locally and reports atBottom=false", () => {
  const h = makeHarness({ alt: false });
  h.listeners.touchstart({ touches: [{ clientY: 200 }] });
  h.listeners.touchmove({ touches: [{ clientY: 300 }] });
  h.listeners.touchend();
  assert(h.scrolled.some((n) => n < 0), "expected local negative scrollLines");
  const st = JSON.parse(h.win.msaTerm.scrollState());
  assert.strictEqual(st.atBottom, false);
});

check("A6: OSC 9, OSC 777 and bell notify Android bridge", () => {
  const h = makeHarness();
  h.oscHandlers[9]("Agent finished");
  h.oscHandlers[777]("notify;OpenCode;Waiting for approval");
  h.triggerBell();
  assert.strictEqual(h.notifies[0].body, "Agent finished");
  assert.strictEqual(h.notifies[1].title, "OpenCode");
  assert.strictEqual(h.notifies[1].body, "Waiting for approval");
  assert.strictEqual(h.notifies[2].title, "bell");
});

check("A8: light and dark themes define full 16 ANSI colors with >=4.5:1 contrast and answer OSC 11", () => {
  const h = makeHarness();
  for (const isDark of [true, false]) {
    h.win.msaTerm.setDark(isDark);
    const t = h.win.msaTerm.getTheme();
    const keys = ["foreground","black","red","green","yellow","blue","magenta","cyan","white",
      "brightBlack","brightRed","brightGreen","brightYellow","brightBlue","brightMagenta","brightCyan","brightWhite"];
    for (const k of keys) {
      assert(t[k], `missing ${k} in ${isDark ? "dark" : "light"} theme`);
      const c = contrast(t.background, t[k]);
      assert(c >= 4.5, `${isDark ? "dark" : "light"}.${k} contrast ${c.toFixed(2)} < 4.5`);
    }
  }
  h.win.msaTerm.setDark(false);
  h.oscHandlers[11]("?");
  assert(h.inputs.some((s) => s.includes("rgb:fafa/fbfb/fdfd")), "expected light OSC 11 reply");
});

console.log(passed + " passed");
