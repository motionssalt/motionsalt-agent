"""Drive `agy login --no-browser` with plain pipes: it prints a Google URL, then reads the
authorization code (or the full callback URL) from one stdin line."""
import asyncio
import os
import re

URL_RE = re.compile(r"https://accounts\.google\.com/\S+")


class LoginSession:
    def __init__(self, agy="agy", env=None):
        self.agy, self.env = agy, env or {}
        self.proc = None
        self.url = None
        self.output = []
        self.error = None
        self.done = asyncio.Event()
        self.ok = False
        self._reader = None

    async def start(self, timeout=30):
        env = dict(os.environ)
        env.update(self.env)
        self.proc = await asyncio.create_subprocess_exec(
            self.agy, "login", "--no-browser", stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.STDOUT, env=env)
        got = asyncio.get_running_loop().create_future()
        self._reader = asyncio.create_task(self._read(got))
        self._timeout = asyncio.create_task(self._expire(600))
        try:
            await asyncio.wait_for(got, timeout)
        except asyncio.TimeoutError:
            await self.cancel()
            raise RuntimeError("agy did not print a sign-in link: " + " | ".join(self.output[-3:]))
        return self.url

    async def _read(self, got):
        while True:
            line = await self.proc.stdout.readline()
            if not line:
                break
            txt = line.decode("utf-8", "replace").rstrip()
            self.output.append(txt[-400:])
            m = URL_RE.search(txt)
            if m and not self.url:
                self.url = m.group(0)
                if not got.done():
                    got.set_result(True)
        rc = await self.proc.wait()
        self.ok = rc == 0
        if not self.ok:
            self.error = _friendly(self.output)
        if not got.done():
            got.set_exception(RuntimeError(self.error or "agy exited before printing a link"))
        self.done.set()

    async def _expire(self, secs):
        await asyncio.sleep(secs)
        await self.cancel()

    async def submit(self, code, timeout=90):
        if self.proc is None or self.proc.returncode is not None:
            raise RuntimeError("sign-in is not waiting for a code. Start it again.")
        self.proc.stdin.write((code.strip() + "\n").encode())
        await self.proc.stdin.drain()
        try:
            await asyncio.wait_for(self.done.wait(), timeout)
        except asyncio.TimeoutError:
            await self.cancel()
            return False, "Google did not answer in time."
        return self.ok, self.error

    async def cancel(self):
        for t in (getattr(self, "_timeout", None),):
            if t:
                t.cancel()
        if self.proc and self.proc.returncode is None:
            self.proc.kill()
        self.done.set()


def _friendly(lines):
    text = " ".join(lines[-6:])
    if "invalid_grant" in text:
        return "Google rejected that code. Sign in again and paste the new code."
    return "Sign-in failed: " + (lines[-1] if lines else "unknown error")[:200]


async def status(agy="agy", env=None):
    e = dict(os.environ)
    e.update(env or {})
    p = await asyncio.create_subprocess_exec(agy, "login", "--status", stdout=asyncio.subprocess.PIPE,
                                             stderr=asyncio.subprocess.STDOUT, env=e)
    try:
        out, _ = await asyncio.wait_for(p.communicate(), 30)
    except asyncio.TimeoutError:
        try:
            p.kill()
        except ProcessLookupError:
            pass
        return False, "Checking the Antigravity sign-in timed out."
    return p.returncode == 0, out.decode("utf-8", "replace").strip()[:300]
