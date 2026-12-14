#!/usr/bin/env python3
"""Publish a log file to the ci-logs branch through the Contents API (no git push)."""
import base64, json, os, sys, urllib.request, urllib.error
name, path = sys.argv[1], sys.argv[2]
repo, tok = os.environ["GITHUB_REPOSITORY"], os.environ["GITHUB_TOKEN"]
import re
raw = open(path, "rb").read().decode("utf-8", "replace")
raw = re.sub(r"(gh[pousr]_|github_pat_)[A-Za-z0-9_]{10,}", "[REDACTED-GH-TOKEN]", raw)
raw = re.sub(r"eyJ[A-Za-z0-9_\-]{20,}", "[REDACTED-JWT]", raw)
data = raw.encode()[-120000:]
url = f"https://api.github.com/repos/{repo}/contents/logs/{name}.txt"
body = json.dumps({"message": f"log {name}", "branch": "ci-logs", "content": base64.b64encode(data).decode()}).encode()
req = urllib.request.Request(url, data=body, method="PUT", headers={"Authorization": "Bearer " + tok, "Accept": "application/vnd.github+json"})
import time
last = None
for attempt in range(6):
    try:
        req = urllib.request.Request(url, data=body, method="PUT", headers={"Authorization": "Bearer " + tok, "Accept": "application/vnd.github+json"})
        print(urllib.request.urlopen(req).status); sys.exit(0)
    except urllib.error.HTTPError as e:
        last = "PUBLISH FAILED %s %s" % (e.code, e.read()[:300])
        if e.code not in (409, 422, 500, 502, 503):
            break
    except Exception as e:
        last = "PUBLISH EXC %r" % (e,)
    time.sleep(2 + attempt * 2)  # concurrent workflows race on the same branch
print("::error::" + str(last).replace("\n", " ")); sys.exit(1)
