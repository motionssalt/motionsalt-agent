#!/usr/bin/env python3
"""Strict fake of the real agy sign-in surface (modelled on the live agy 1.5.30 and the failure seen on Victor's runtime).
Rejects unknown arguments the way the real CLI does (unknown words are prompts), needs a TTY for the menu, and prints
the OAuth URL after "Continue with Google"."""
import json, os, sys, time
from pathlib import Path

home = Path(os.environ.get("HOME", str(Path.home())))
auth = home / ".gemini" / "antigravity-cli" / "antigravity-oauth-token"
args = sys.argv[1:]
MODE = os.environ.get("FAKE_AGY_MODE", "menu-only")  # menu-only: `agy login ...` is rejected (as on Victor's runtime)

def reject():
    print("Prompts are read only from -p/--print, -i/--prompt-interactive, or stdin, so this argument would have been ignored.", flush=True)
    sys.exit(1)

if args == ["--version"]:
    print("1.5.30-strict"); sys.exit(0)
if args and args[0] == "login" and os.environ.get("FAKE_NO_LOGIN_CMD") == "1":
    print('Error: unexpected argument "login"'); sys.exit(1)
if args == ["models"]:
    if auth.exists():
        print("gemini-4-hydrogen  Gemini 4 Hydrogen"); sys.exit(0)
    print("Fetching available models..."); sys.exit(0)
if args == ["login", "--status"]:
    if auth.exists():
        print("Signed in"); sys.exit(0)
    print("Error: not signed in; run 'agy login' to sign in"); sys.exit(1)
direct = False
if args == ["login", "--no-browser"] and MODE != "menu-only":
    args, direct = [], True  # this build supports the subcommand: prints the URL straight away
elif args:
    reject()

if not sys.stdin.isatty():
    print("Error: not a terminal"); sys.exit(1)
if os.environ.get("FAKE_PRE_WIZARD") == "1":
    print("tool: write_file main.go\r\n accent: highlighted text\r\n dim: press Enter to continue\r\n[Next]", flush=True)
    sys.stdin.readline()
if not direct:
    if os.environ.get("FAKE_MENU") == "cloud-first":
        items = ["Use a Google Cloud project", "Sign in with Google"]
    else:
        items = ["Continue with Google", "Use a Google Cloud project"]
    print("Welcome to the Antigravity CLI. You are currently not signed in.\r\n Select login method:\r\n > 1. %s\r\n2. %s\r\n↑/↓ Navigate · enter Select" % tuple(items), flush=True)
    line = sys.stdin.readline()
    if os.environ.get("FAKE_MENU") == "cloud-first" and "\x1b[B" not in line:
        print("Project ID prompt: Enter your Google Cloud project", flush=True); time.sleep(30); sys.exit(1)
url = ("https://accounts.google.com/o/oauth2/auth?access_type=offline&client_id=fake.apps.googleusercontent.com"
       "&code_challenge=abcdefghijklmnopqrstuvwxyz0123456789ABCDEFGH&redirect_uri=https%3A%2F%2Fantigravity.google%2Foauth-callback"
       "&response_type=code&scope=https%3A%2F%2Fwww.googleapis.com%2Fauth%2Fflexible-api&state=fakestate123456789")
print("\x1b[2K Signing in...Your browser should open automatically. If not:\r\n\r\n " + url + "\r\n\r\n authorization code...", flush=True)
code = sys.stdin.readline().strip()
if "bad" in code:
    print('Error: token exchange failed: oauth2: "invalid_grant"', flush=True)
    time.sleep(30); sys.exit(1)
if os.environ.get("FAKE_POST_LOGIN") == "confirm":
    # real agy moves on to a first-run model screen; credentials are only usable after it is confirmed
    print("\x1b[2K ↑/↓ Navigate · enter Confirm\r\nGemini 4 Hydrogen · high", flush=True)
    sys.stdin.readline()
auth.parent.mkdir(parents=True, exist_ok=True)
auth.write_text(json.dumps({"access_token": "tok-fake"}))
if os.environ.get("FAKE_POST_LOGIN") == "late-wizard":
    time.sleep(1.5)
    print("\x1b[2K ↑/↓ Navigate · enter Confirm\r\nGemini 4 Hydrogen · high", flush=True)
    sys.stdin.readline()
    (home / ".gemini" / "onboarded").write_text("1")
print("Signed in. Starting session...", flush=True)
time.sleep(60)
