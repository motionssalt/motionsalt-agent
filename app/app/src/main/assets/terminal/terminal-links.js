/* Link finding for the terminal screen. Pure functions, no DOM: tested with node (app/terminal-js-tests).
 *
 * rows: [{text: string, wrapped: boolean}] where wrapped = "this row continues the previous one" (xterm's soft wrap).
 * agy can also wrap a long URL itself (hard wrap at the terminal width, maybe indented), so a row that fills the
 * width and ends inside an unfinished URL is joined to the next row as well.
 * Returns links as {url, start:{row,col}, end:{row,col}} (0-based, end exclusive, same row/col space as `rows`).
 */
(function (root) {
  var URL_RE = /https?:\/\/[^\s<>"'`\u2502\u2503\u2551|]+/g;
  var OPEN_URL_AT_END = /https?:\/\/[^\s<>"'`\u2502\u2503\u2551|]*$/;

  function trimUrl(u) {
    for (;;) {
      var last = u.charAt(u.length - 1);
      if (!last) return u;
      if (".,;:!?'\"".indexOf(last) >= 0) { u = u.slice(0, -1); continue; }
      var pairs = { ")": "(", "]": "[", "}": "{", ">": "<" };
      if (pairs[last]) {
        var open = pairs[last];
        var opens = u.split(open).length - 1, closes = u.split(last).length - 1;
        if (closes > opens) { u = u.slice(0, -1); continue; }
      }
      return u;
    }
  }

  /** Group rows into logical lines. Each logical line: {text, segs:[{row, from, to, lead}]}. */
  function logicalLines(rows, cols) {
    var lines = [], cur = null;
    for (var i = 0; i < rows.length; i++) {
      var t = rows[i].text.replace(/\s+$/, "");
      var join = false, lead = 0;
      if (cur) {
        if (rows[i].wrapped) {
          join = true;
        } else {
          var prev = rows[i - 1].text.replace(/\s+$/, "");
          var full = prev.length >= cols - 2;
          var m = /^\s*/.exec(t);
          var body = t.slice(m[0].length);
          var startsOk = body.length > 0 && !/\s/.test(body);   // a URL continuation has no spaces
          if (full && OPEN_URL_AT_END.test(cur.text) && startsOk) { join = true; lead = m[0].length; }
        }
      }
      if (join) {
        var from = cur.text.length;
        cur.text += t.slice(lead);
        cur.segs.push({ row: i, from: from, to: cur.text.length, lead: lead });
      } else {
        cur = { text: t, segs: [{ row: i, from: 0, to: t.length, lead: 0 }] };
        lines.push(cur);
      }
    }
    return lines;
  }

  function locate(line, idx, isEnd) {
    for (var s = 0; s < line.segs.length; s++) {
      var seg = line.segs[s];
      if (idx >= seg.from && (idx < seg.to || (isEnd && idx <= seg.to))) {
        return { row: seg.row, col: idx - seg.from + seg.lead };
      }
    }
    var l = line.segs[line.segs.length - 1];
    return { row: l.row, col: l.to - l.from + l.lead };
  }

  function findLinks(rows, cols) {
    var out = [];
    logicalLines(rows, cols).forEach(function (line) {
      URL_RE.lastIndex = 0;
      var m;
      while ((m = URL_RE.exec(line.text)) !== null) {
        var url = trimUrl(m[0]);
        if (url.length < 11) continue;
        out.push({ url: url, start: locate(line, m.index, false), end: locate(line, m.index + url.length, true) });
      }
    });
    return out;
  }

  var SIGN_IN_RE = /^https:\/\/(accounts\.google\.[a-z.]+\/|antigravity\.google\/)/;
  function signInLinks(links) {
    var seen = {}, res = [];
    links.forEach(function (l) {
      if (SIGN_IN_RE.test(l.url) && !seen[l.url]) { seen[l.url] = 1; res.push(l.url); }
    });
    return res;
  }

  var api = { findLinks: findLinks, logicalLines: logicalLines, signInLinks: signInLinks, trimUrl: trimUrl };
  if (typeof module !== "undefined" && module.exports) module.exports = api;
  root.MsaLinks = api;
})(typeof window !== "undefined" ? window : globalThis);
