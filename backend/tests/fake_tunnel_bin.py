#!/usr/bin/env python3
"""Scripted stand-in for cloudflared and ssh tunnel providers (tests only)."""

import os
import sys
import time

args = sys.argv[1:]
if args[:1] == ["--version"]:
    print("cloudflared version 2026.3.0-fake", flush=True)
    sys.exit(0)

proto = "default"
if "--protocol" in args:
    proto = args[args.index("--protocol") + 1]
elif any("pinggy" in a for a in args):
    proto = "pinggy"
elif any("localhost.run" in a for a in args):
    proto = "localhost.run"

plan = dict(p.split("=", 1) for p in os.environ.get("FAKE_CF_PLAN", "default=ok").split(",") if "=" in p)
scenario = plan.get(proto, plan.get("default", "ok"))
count_file = os.environ.get("FAKE_CF_COUNT_FILE")
if count_file:
    with open(count_file, "a", encoding="utf-8") as f:
        f.write(proto + "\n")

def out(msg):
    print(msg, flush=True)

if scenario == "ok":
    if proto == "pinggy":
        out("https://fake123.a.free.pinggy.link")
    elif proto == "localhost.run":
        out("https://fake123.lhr.life")
    else:
        out(f"INF |  https://fake-{proto}.trycloudflare.com  |")
    time.sleep(60)
elif scenario == "ok_second_try":
    # Fail first time called for this proto, succeed second time
    seen = 0
    if count_file and os.path.exists(count_file):
        with open(count_file, encoding="utf-8") as f:
            seen = sum(1 for ln in f if ln.strip() == proto)
    if seen <= 1:
        out("Connection closed by 1.2.3.4 port 443")
        sys.exit(255)
    out("https://fake-retry.a.free.pinggy.link")
    time.sleep(60)
elif scenario == "429":
    out("INF Requesting new quick Tunnel on trycloudflare.com...")
    out("ERR failed to unmarshal quick Tunnel: quick tunnel provisioning failed with status 429: [10000] Tunnelstore request failed")
    sys.exit(1)
elif scenario == "429_retry_after":
    out("quick tunnel provisioning failed with status 429: Retry-After: 25")
    sys.exit(1)
elif scenario == "net_fail":
    out("Connection closed by 1.2.3.4 port 443")
    sys.exit(255)
else:
    out("unknown failure")
    sys.exit(1)
