"""Minimal Agent Client Protocol (JSON-RPC over stdio, newline delimited) client for `agy acp`.

We advertise NO fs/terminal client capabilities, so agy runs commands and edits files itself and we
only render what it reports. Permission requests are forwarded to the app (or auto-approved)."""
import asyncio
import json
import os
from collections import deque


class AcpError(Exception):
    def __init__(self, message, code=None):
        super().__init__(message)
        self.code = code


class AcpClient:
    def __init__(self, argv, env=None, cwd=None, on_update=None, on_permission=None, on_exit=None):
        self.argv, self.env, self.cwd = argv, env, cwd
        self.on_update, self.on_permission, self.on_exit = on_update, on_permission, on_exit
        self.proc = None
        self._id = 0
        self._pending = {}
        self.stderr_tail = deque(maxlen=60)
        self.agent_info = {}
        self.auth_methods = []
        self.capabilities = {}
        self._tasks = []

    async def start(self):
        from .agentcfg import scrub_env
        env = dict(os.environ)
        env.update(self.env or {})
        env = scrub_env(env)
        self.proc = await asyncio.create_subprocess_exec(
            *self.argv, stdin=asyncio.subprocess.PIPE, stdout=asyncio.subprocess.PIPE,
            stderr=asyncio.subprocess.PIPE, env=env, cwd=self.cwd, limit=64 * 1024 * 1024)
        self._tasks = [asyncio.create_task(self._read_stdout()), asyncio.create_task(self._read_stderr())]
        res = await self.request("initialize", {"protocolVersion": 1, "clientCapabilities": {},
                                                "clientInfo": {"name": "motionsalt-agent", "version": "1"}}, timeout=60)
        self.agent_info = res.get("agentInfo", {})
        self.auth_methods = res.get("authMethods", [])
        self.capabilities = res.get("agentCapabilities", {})
        return res

    @property
    def alive(self):
        return self.proc is not None and self.proc.returncode is None

    async def _read_stderr(self):
        while True:
            line = await self.proc.stderr.readline()
            if not line:
                return
            self.stderr_tail.append(line.decode("utf-8", "replace").rstrip()[:300])

    async def _read_stdout(self):
        try:
            while True:
                line = await self.proc.stdout.readline()
                if not line:
                    break
                try:
                    msg = json.loads(line)
                except ValueError:
                    continue
                asyncio.create_task(self._dispatch(msg))
        finally:
            for fut in list(self._pending.values()):
                if not fut.done():
                    fut.set_exception(AcpError("agy stopped unexpectedly"))
            if self.on_exit:
                try:
                    await self.on_exit()
                except Exception:  # noqa: BLE001
                    pass

    async def _dispatch(self, msg):
        if "method" in msg and "id" in msg:          # request from agent
            await self._handle_agent_request(msg)
        elif "method" in msg:                          # notification
            if msg["method"] == "session/update" and self.on_update:
                await _maybe(self.on_update(msg.get("params") or {}))
        elif "id" in msg:
            fut = self._pending.pop(msg["id"], None)
            if fut and not fut.done():
                if "error" in msg:
                    e = msg["error"] or {}
                    fut.set_exception(AcpError(e.get("message", "error"), e.get("code")))
                else:
                    fut.set_result(msg.get("result") or {})

    async def _handle_agent_request(self, msg):
        m, params, rid = msg["method"], msg.get("params") or {}, msg["id"]
        if m == "session/request_permission" and self.on_permission:
            try:
                option_id = await self.on_permission(params)
                if option_id is None:
                    result = {"outcome": {"outcome": "cancelled"}}
                else:
                    result = {"outcome": {"outcome": "selected", "optionId": option_id}}
                await self._send({"jsonrpc": "2.0", "id": rid, "result": result})
            except Exception as e:  # noqa: BLE001
                await self._send({"jsonrpc": "2.0", "id": rid, "error": {"code": -32603, "message": str(e)}})
        else:
            await self._send({"jsonrpc": "2.0", "id": rid, "error": {"code": -32601, "message": "not supported by this client"}})

    async def _send(self, obj):
        if not self.alive:
            raise AcpError("agy is not running")
        self.proc.stdin.write((json.dumps(obj, separators=(",", ":")) + "\n").encode())
        await self.proc.stdin.drain()

    async def request(self, method, params=None, timeout=None):
        self._id += 1
        rid = self._id
        fut = asyncio.get_running_loop().create_future()
        self._pending[rid] = fut
        await self._send({"jsonrpc": "2.0", "id": rid, "method": method, "params": params or {}})
        try:
            return await asyncio.wait_for(fut, timeout)
        except asyncio.TimeoutError:
            self._pending.pop(rid, None)
            raise AcpError(f"{method} timed out")

    async def notify(self, method, params=None):
        await self._send({"jsonrpc": "2.0", "method": method, "params": params or {}})

    # ---- typed helpers ---------------------------------------------------------------------
    async def new_session(self, cwd):
        return await self.request("session/new", {"cwd": cwd, "mcpServers": []}, timeout=120)

    async def load_session(self, session_id, cwd):
        return await self.request("session/load", {"sessionId": session_id, "cwd": cwd, "mcpServers": []}, timeout=120)

    async def prompt(self, session_id, blocks):
        return await self.request("session/prompt", {"sessionId": session_id, "prompt": blocks})

    async def cancel(self, session_id):
        await self.notify("session/cancel", {"sessionId": session_id})

    async def set_model(self, session_id, model_id):
        last = None
        for method, params in (("session/set_model", {"sessionId": session_id, "modelId": model_id}),
                               ("session/set_config_option", {"sessionId": session_id, "configId": "model", "value": model_id})):
            try:
                return await self.request(method, params, timeout=30)
            except AcpError as e:
                last = e
        raise last

    async def close(self):
        if self.alive:
            try:
                self.proc.terminate()
                await asyncio.wait_for(self.proc.wait(), 5)
            except Exception:  # noqa: BLE001
                try:
                    self.proc.kill()
                except Exception:  # noqa: BLE001
                    pass
        for t in self._tasks:
            t.cancel()


async def _maybe(x):
    if asyncio.iscoroutine(x):
        await x
