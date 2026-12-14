// Run: node app/terminal-js-tests/links.test.js   (no dependencies)
const assert = require("assert");
const L = require("../app/src/main/assets/terminal/terminal-links.js");
const rows = (arr, wrappedIdx = []) => arr.map((t, i) => ({ text: t, wrapped: wrappedIdx.includes(i) }));
let n = 0;
function t(name, fn) { fn(); n++; console.log("ok  " + name); }

t("single url on one row", () => {
  const r = L.findLinks(rows(["Open https://accounts.google.com/o/oauth2/auth?x=1 now"]), 80);
  assert.strictEqual(r.length, 1);
  assert.strictEqual(r[0].url, "https://accounts.google.com/o/oauth2/auth?x=1");
  assert.deepStrictEqual(r[0].start, { row: 0, col: 5 });
});
t("trailing punctuation and parentheses are not part of the url", () => {
  assert.strictEqual(L.findLinks(rows(["see https://example.com/a."]), 80)[0].url, "https://example.com/a");
  assert.strictEqual(L.findLinks(rows(["(https://example.com/a)"]), 80)[0].url, "https://example.com/a");
  assert.strictEqual(L.findLinks(rows(["https://example.com/a_(b)"]), 80)[0].url, "https://example.com/a_(b)");
});
t("soft-wrapped url (xterm wrapped flag) is one link spanning rows", () => {
  const r = L.findLinks(rows(["https://accounts.google.com/o/oau", "th2/auth?client_id=abc&state=xyz"], [1]), 33);
  assert.strictEqual(r.length, 1);
  assert.strictEqual(r[0].url, "https://accounts.google.com/o/oauth2/auth?client_id=abc&state=xyz");
  assert.deepStrictEqual(r[0].start, { row: 0, col: 0 });
  assert.strictEqual(r[0].end.row, 1);
});
t("hard-wrapped url (agy wraps at the width, continuation indented) is joined", () => {
  const cols = 30;
  const full = "https://accounts.google.com/o/oauth2/auth?client_id=123&redirect_uri=https://antigravity.google/oauth-callback&state=abcdef";
  const rowsArr = [];
  for (let i = 0; i < full.length; i += cols - 2) rowsArr.push((i ? "  " : "") + full.slice(i, i + cols - 2).padEnd(cols - 2 + (i ? 2 : 0), "").slice(0, cols));
  // make every non-final row exactly `cols` wide like a real terminal row
  const fixed = rowsArr.map((s, i) => (i < rowsArr.length - 1 ? s.padEnd(cols, "x").slice(0, cols) : s));
  // rebuild precisely: chunks of (cols-2) chars after a 2-space indent
  const chunks = [full.slice(0, cols)];
  let pos = cols;
  while (pos < full.length) { chunks.push("  " + full.slice(pos, pos + cols - 2)); pos += cols - 2; }
  const r = L.findLinks(rows(chunks), cols);
  assert.strictEqual(r.length, 1, JSON.stringify(chunks));
  assert.strictEqual(r[0].url, full);
  assert.deepStrictEqual(r[0].start, { row: 0, col: 0 });
  assert.strictEqual(r[0].end.row, chunks.length - 1);
  assert.strictEqual(r[0].end.col, chunks[chunks.length - 1].length);
});
t("ordinary full-width text is NOT joined onto the next row", () => {
  const a = "x".repeat(40);
  const r = L.findLinks(rows([a, "https://example.com/next"]), 40);
  assert.strictEqual(r.length, 1);
  assert.strictEqual(r[0].url, "https://example.com/next");
  assert.deepStrictEqual(r[0].start, { row: 1, col: 0 });
});
t("a url followed by a normal sentence row is not extended", () => {
  const first = "go to https://example.com/abcdefghij";
  const r = L.findLinks(rows([first, "and then press enter to continue"]), first.length);
  assert.strictEqual(r[0].url, "https://example.com/abcdefghij");
});
t("box drawing border stops the link", () => {
  assert.strictEqual(L.findLinks(rows(["\u2502 https://example.com/page \u2502"]), 60)[0].url, "https://example.com/page");
});
t("two links, sign-in detection", () => {
  const links = L.findLinks(rows(["a https://example.com/x", "b https://accounts.google.com/o/oauth2/auth?state=1"]), 80);
  assert.strictEqual(links.length, 2);
  assert.deepStrictEqual(L.signInLinks(links), ["https://accounts.google.com/o/oauth2/auth?state=1"]);
  assert.deepStrictEqual(L.signInLinks(L.findLinks(rows(["http://accounts.google.com/x"]), 80)), []); // https only
  assert.deepStrictEqual(L.signInLinks(L.findLinks(rows(["https://evil.example/accounts.google.com/"]), 80)), []);
});
t("javascript: and file: are never links", () => {
  assert.strictEqual(L.findLinks(rows(["javascript:alert(1) file:///etc/passwd"]), 80).length, 0);
});
console.log(n + " passed");
