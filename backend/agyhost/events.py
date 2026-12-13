"""Turn ACP `session/update` payloads into compact app events (the only thing the phone parses).

Event shapes ("t" = type):
  text{text} thought{text} plan{entries[{content,status}]}
  tool{id,kind,title,status,command?,cwd?,input?,output?,files?[{path,diff,added,removed}],paths?[...]}
  tool_update{id,status?,title?,output?,files?,exit_code?}
  permission{id,tool_id,title,options[{id,name,kind}]}   permission_result{id,option,name}
  user{text,attachments[]}  error{text}  turn_end{reason,usage?}
"""
import difflib
import json

KINDS = {"execute", "edit", "read", "search", "fetch", "think", "delete", "move", "switch_mode", "other"}
MAX_OUT = 20000


def _clip(s, n=MAX_OUT):
    s = s if isinstance(s, str) else json.dumps(s, ensure_ascii=False)
    return s if len(s) <= n else s[:n // 2] + "\n... (output shortened) ...\n" + s[-n // 2:]


def unified_diff(path, old, new):
    old_l = (old or "").splitlines(keepends=True)
    new_l = (new or "").splitlines(keepends=True)
    diff = list(difflib.unified_diff(old_l, new_l, fromfile="a/" + path, tofile="b/" + path, n=3))
    added = sum(1 for l in diff if l.startswith("+") and not l.startswith("+++"))
    removed = sum(1 for l in diff if l.startswith("-") and not l.startswith("---"))
    return {"path": path, "diff": _clip("".join(diff), 40000), "added": added, "removed": removed,
            "new_file": old in (None, "") and bool(new)}


def _content_parts(content):
    text, files = [], []
    for item in content or []:
        if not isinstance(item, dict):
            continue
        t = item.get("type")
        if t == "content":
            c = item.get("content") or {}
            if c.get("type") == "text":
                text.append(c.get("text", ""))
            elif c.get("type") in ("image", "audio"):
                text.append(f"[{c['type']}]")
            elif c.get("type") == "resource":
                r = c.get("resource") or {}
                text.append(r.get("text") or r.get("uri", ""))
        elif t == "diff":
            files.append(unified_diff(item.get("path", ""), item.get("oldText"), item.get("newText")))
        elif t == "terminal":
            text.append("")
    return "\n".join(x for x in text if x), files


def _raw(d, *keys):
    for k in keys:
        v = d.get(k)
        if v:
            return v
    return None


def _command_of(raw_in, title):
    if isinstance(raw_in, dict):
        c = _raw(raw_in, "command", "CommandLine", "cmd", "commandLine")
        if isinstance(c, list):
            c = " ".join(map(str, c))
        if c:
            return str(c)
    return title if title and len(title) < 400 else None


def to_event(update):
    """One ACP update -> app event dict, or None to ignore."""
    kind = update.get("sessionUpdate")
    if kind == "agent_message_chunk":
        c = update.get("content") or {}
        return {"t": "text", "text": c.get("text", "")} if c.get("type", "text") == "text" else None
    if kind == "agent_thought_chunk":
        c = update.get("content") or {}
        return {"t": "thought", "text": c.get("text", "")}
    if kind == "plan":
        return {"t": "plan", "entries": [{"content": e.get("content", ""), "status": e.get("status", "pending")}
                                         for e in update.get("entries", [])]}
    if kind == "tool_call":
        raw_in = update.get("rawInput")
        text, files = _content_parts(update.get("content"))
        k = update.get("kind") if update.get("kind") in KINDS else "other"
        ev = {"t": "tool", "id": update.get("toolCallId", ""), "kind": k, "title": update.get("title", "Tool"),
              "status": update.get("status", "pending")}
        if k == "execute":
            cmd = _command_of(raw_in, update.get("title"))
            if cmd:
                ev["command"] = cmd
            if isinstance(raw_in, dict) and _raw(raw_in, "cwd", "Cwd", "workdir"):
                ev["cwd"] = str(_raw(raw_in, "cwd", "Cwd", "workdir"))
        if isinstance(raw_in, dict) and k != "execute":
            ev["input"] = _clip(raw_in, 2000)
        if text:
            ev["output"] = _clip(text)
        if files:
            ev["files"] = files
        locs = [l.get("path") for l in update.get("locations") or [] if isinstance(l, dict) and l.get("path")]
        if locs:
            ev["paths"] = locs[:20]
        return ev
    if kind == "tool_call_update":
        text, files = _content_parts(update.get("content"))
        ev = {"t": "tool_update", "id": update.get("toolCallId", "")}
        for k in ("status", "title"):
            if update.get(k):
                ev[k] = update[k]
        raw_out = update.get("rawOutput")
        if isinstance(raw_out, dict):
            code = raw_out.get("exit_code", raw_out.get("exitCode"))
            if isinstance(code, int):
                ev["exit_code"] = code
            if not text:
                text = _raw(raw_out, "output", "stdout", "formatted_output") or ""
                if isinstance(text, (dict, list)):
                    text = json.dumps(text)
                err = raw_out.get("stderr")
                if err:
                    text = (text + "\n" if text else "") + str(err)
        elif isinstance(raw_out, str) and not text:
            text = raw_out
        if text:
            ev["output"] = _clip(text)
        if files:
            ev["files"] = files
        return ev
    return None


def permission_event(req_id, params):
    tc = params.get("toolCall") or {}
    return {"t": "permission", "id": req_id, "tool_id": tc.get("toolCallId", ""),
            "title": tc.get("title") or "Permission needed",
            "options": [{"id": o.get("optionId"), "name": o.get("name", ""), "kind": o.get("kind", "")}
                        for o in params.get("options", [])]}


def coalesce(events):
    """Merge consecutive text/thought chunks and fold tool_updates into their tool cards (for storage)."""
    out, tools = [], {}
    for ev in events:
        t = ev.get("t")
        if t in ("text", "thought") and out and out[-1].get("t") == t:
            out[-1]["text"] += ev.get("text", "")
        elif t == "tool_update" and ev.get("id") in tools:
            card = tools[ev["id"]]
            for k in ("status", "title", "exit_code"):
                if k in ev:
                    card[k] = ev[k]
            if "output" in ev:
                card["output"] = ev["output"]
            if "files" in ev:
                card["files"] = ev["files"]
        else:
            ev = dict(ev)
            out.append(ev)
            if t == "tool":
                tools[ev["id"]] = ev
    return out
