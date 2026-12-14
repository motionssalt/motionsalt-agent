"""Pure-Starlette ASGI host for Termux (no pydantic-core / Rust wheels required)."""
from __future__ import annotations

import asyncio
import json
import os
import time
from typing import Optional

from starlette.applications import Starlette
from starlette.middleware.base import BaseHTTPMiddleware
from starlette.background import BackgroundTask
from starlette.exceptions import HTTPException
from starlette.requests import Request
from starlette.responses import FileResponse, JSONResponse
from starlette.routing import Route, WebSocketRoute
from starlette.websockets import WebSocket, WebSocketDisconnect

from . import auth, termfiles
from .diaglog import LogBuffer
from .github_store import GitHubError, PublicRepoRefused
from .runner import AgentSessionManager, agy_version, is_termux_env
from .terminal import TerminalManager, clamp_size
from .termstate import open_terminal_session

_CLOUDFLARE_HIJACKED = {502, 504} | set(range(520, 530))


async def _json_body(request: Request) -> dict:
    try:
        data = await request.json()
        return data if isinstance(data, dict) else {}
    except Exception as exc:  # noqa: BLE001
        raise HTTPException(status_code=400, detail=f"Invalid JSON body: {exc}") from exc


def create_starlette_app(
    manager: AgentSessionManager,
    session_token: str,
    session_id: str = "local",
    log: Optional[LogBuffer] = None,
    terminal: Optional[TerminalManager] = None,
) -> Starlette:
    started_at = time.monotonic()
    log = log or LogBuffer()
    version_cache = {"v": None}
    app_state_restarts = {"n": 0}

    def _need_term() -> TerminalManager:
        if terminal is None:
            raise HTTPException(status_code=503, detail="Terminal mode is not enabled on this host.")
        return terminal

    async def health(request: Request):
        if version_cache["v"] in (None, "unknown"):
            version_cache["v"] = await asyncio.to_thread(agy_version, manager.agy_bin, manager.env())
        return JSONResponse({
            "ok": True,
            "session_id": session_id,
            "uptime_s": round(time.monotonic() - started_at, 1),
            "agy_version": version_cache["v"],
            "restarts": app.state.restarts,
            "last_error": log.last_error,
            "mode": "termux" if is_termux_env() else "linux",
            "workdir": terminal.cwd if terminal else "",
        })

    async def get_log(request: Request):
        raw_lines = request.query_params.get("lines", "200")
        try:
            lines = int(raw_lines)
        except ValueError:
            lines = 200
        return JSONResponse({"log": log.text(max(10, min(lines, 400))), "last_error": log.last_error})

    async def session_shutdown(request: Request):
        asyncio.create_task(manager.shutdown())
        return JSONResponse({"ok": True})

    async def term_status(request: Request):
        return JSONResponse(_need_term().status())

    async def term_start(request: Request):
        tm = _need_term()
        body = await _json_body(request)
        cols = int(body.get("cols", 80))
        rows = int(body.get("rows", 24))
        restart = bool(body.get("restart", False))
        try:
            if restart:
                await tm.restart(cols, rows)
            else:
                await tm.ensure(cols, rows)
        except Exception as e:  # noqa: BLE001
            log.note(f"term/start failed: {type(e).__name__}: {e}", "ERROR")
            raise HTTPException(status_code=424, detail=log.redact(f"Could not start the terminal: {e}"))
        return JSONResponse({"ok": True, **tm.status()})

    async def term_stop(request: Request):
        await _need_term().stop()
        return JSONResponse({"ok": True})

    async def term_session(request: Request):
        tm = _need_term()
        body = await _json_body(request)
        github_pat = str(body.get("github_pat") or "")
        account_id = str(body.get("account_id") or "")
        data_repo = str(body.get("data_repo") or "motionssalt/motionsalt-agent-data")
        if github_pat.strip():
            log.add_secret(github_pat.strip())
        try:
            res = await open_terminal_session(manager, github_pat, account_id, data_repo, tm.cwd, log=log.note)
            return JSONResponse(res)
        except PublicRepoRefused as e:
            raise HTTPException(status_code=400, detail=str(e))
        except GitHubError as e:
            log.note(f"term/session GitHub error: {e}", "ERROR")
            raise HTTPException(status_code=424, detail=f"Could not reach your data repository: {log.redact(str(e))}")
        except Exception as e:  # noqa: BLE001
            log.note(f"term/session failed: {type(e).__name__}: {e}", "ERROR")
            raise HTTPException(status_code=400, detail=log.redact(str(e)))

    async def term_persist_status(request: Request):
        st = getattr(manager, "term_state", None)
        data = st.status() if st else {
            "restored": {}, "last_saved": {}, "last_error": "", "has_credentials": False,
            "workdir": _need_term().cwd, "enabled": False,
        }
        return JSONResponse(data)

    async def term_persist_save(request: Request):
        st = getattr(manager, "term_state", None)
        if not st:
            raise HTTPException(status_code=409, detail="No account session yet. Open the terminal from the app first.")
        return JSONResponse({"ok": True, "saved": await st.save(force=True)})

    async def term_upload(request: Request):
        tm = _need_term()
        type_arg = (request.query_params.get("type") or "").lower() in ("1", "true", "yes")
        form = await request.form()
        upload = form.get("file")
        if upload is None or not hasattr(upload, "read"):
            raise HTTPException(status_code=400, detail="Missing uploaded file.")
        filename = getattr(upload, "filename", None) or "upload"
        try:
            data = bytearray()
            while True:
                chunk = await upload.read(1024 * 1024)
                if not chunk:
                    break
                data += chunk
                if len(data) > termfiles.MAX_UPLOAD:
                    raise HTTPException(status_code=413, detail="File is larger than 100 MB.")
            dest = await asyncio.to_thread(termfiles.save_upload, tm.cwd, filename, [bytes(data)])
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        typed = False
        if type_arg and tm.session and tm.session.alive:
            tm.session.write((termfiles.quote_for_terminal(str(dest)) + " ").encode())
            typed = True
        return JSONResponse({"ok": True, "path": str(dest), "name": dest.name, "size": dest.stat().st_size, "typed": typed})

    async def term_files(request: Request):
        tm = _need_term()
        path = request.query_params.get("path", "")
        try:
            res = await asyncio.to_thread(termfiles.list_dir, tm.cwd, path)
            return JSONResponse(res)
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        except FileNotFoundError:
            raise HTTPException(status_code=404, detail="Folder not found")

    async def term_download(request: Request):
        tm = _need_term()
        path = request.query_params.get("path", "")
        if not path:
            raise HTTPException(status_code=400, detail="Missing path query parameter")
        try:
            target = await asyncio.to_thread(termfiles.safe_resolve, tm.cwd, path)
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        if not target.exists():
            raise HTTPException(status_code=404, detail="File not found")
        if target.is_dir():
            try:
                z = await asyncio.to_thread(termfiles.zip_dir, target)
            except ValueError as e:
                raise HTTPException(status_code=413, detail=str(e))
            return FileResponse(
                z,
                filename=target.name + ".zip",
                media_type="application/zip",
                background=BackgroundTask(lambda: os.path.exists(z) and os.unlink(z)),
            )
        return FileResponse(path=str(target), filename=target.name)

    async def term_ws(websocket: WebSocket):
        supplied = auth.extract_token(websocket.headers, websocket.query_params)
        if not auth.token_ok(supplied, session_token) or terminal is None:
            await websocket.close(code=4401)
            return
        qp = websocket.query_params
        if qp.get("probe"):
            await websocket.accept()
            await websocket.send_json({"t": "probe", "ok": True, "session_id": session_id})
            await websocket.close()
            return
        cols, rows = clamp_size(qp.get("cols"), qp.get("rows"))
        since = qp.get("since")
        since_n = int(since) if since and since.isdigit() else None
        await websocket.accept()
        try:
            sess = await terminal.ensure(cols, rows)
        except Exception as e:  # noqa: BLE001
            log.note(f"term/ws could not start: {type(e).__name__}: {e}", "ERROR")
            await websocket.send_json({"t": "error", "message": log.redact(f"Could not start the terminal: {e}")})
            await websocket.close(code=1011)
            return
        sess.resize(cols, rows)
        q, replay, seq, partial = sess.subscribe(since_n)
        await websocket.send_json({
            "t": "hello", "alive": sess.alive, "pid": sess.pid, "seq": seq,
            "replay_bytes": len(replay), "cols": sess.cols, "rows": sess.rows,
            "partial": partial, "tmux": terminal.uses_tmux,
        })
        if replay:
            await websocket.send_bytes(replay)
        if sess.alive and since_n is not None:
            sess.redraw()

        async def pump_out():
            while True:
                try:
                    kind, val = await asyncio.wait_for(q.get(), timeout=15.0)
                except asyncio.TimeoutError:
                    await websocket.send_json({"t": "ping"})
                    continue
                if kind == "data":
                    await websocket.send_bytes(val)
                elif kind == "exit":
                    await websocket.send_json({"t": "exit", "code": val})
                else:
                    await websocket.send_json({"t": "overflow"})
                    return

        async def pump_in():
            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    return
                if msg.get("bytes") is not None:
                    sess.write(msg["bytes"])
                    continue
                text = msg.get("text") or ""
                try:
                    obj = json.loads(text)
                except ValueError:
                    continue
                t = obj.get("t")
                if t == "in":
                    sess.write(str(obj.get("d", "")).encode("utf-8"))
                elif t == "resize":
                    c, r = clamp_size(obj.get("cols"), obj.get("rows"))
                    sess.resize(c, r)
                elif t == "ping":
                    await websocket.send_json({"t": "pong"})

        tasks = [asyncio.create_task(pump_out()), asyncio.create_task(pump_in())]
        try:
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        except WebSocketDisconnect:
            pass
        finally:
            for t in tasks:
                t.cancel()
            await asyncio.gather(*tasks, return_exceptions=True)
            sess.unsubscribe(q)
            try:
                await websocket.close()
            except Exception:  # noqa: BLE001
                pass

    routes = [
        Route("/api/v1/health", health, methods=["GET"]),
        Route("/api/v1/log", get_log, methods=["GET"]),
        Route("/api/v1/session/shutdown", session_shutdown, methods=["POST"]),
        Route("/api/v1/term/status", term_status, methods=["GET"]),
        Route("/api/v1/term/start", term_start, methods=["POST"]),
        Route("/api/v1/term/stop", term_stop, methods=["POST"]),
        Route("/api/v1/term/session", term_session, methods=["POST"]),
        Route("/api/v1/term/persist", term_persist_status, methods=["GET"]),
        Route("/api/v1/term/persist/save", term_persist_save, methods=["POST"]),
        Route("/api/v1/term/upload", term_upload, methods=["POST"]),
        Route("/api/v1/term/files", term_files, methods=["GET"]),
        Route("/api/v1/term/files/download", term_download, methods=["GET"]),
        WebSocketRoute("/api/v1/term/ws", term_ws),
    ]

    async def http_exception_handler(request: Request, exc: HTTPException):
        return JSONResponse(status_code=exc.status_code, content={"detail": exc.detail})

    app = Starlette(routes=routes, exception_handlers={HTTPException: http_exception_handler})
    app.state.log = log
    app.state.restarts = app_state_restarts["n"]

    async def auth_middleware(request: Request, call_next):
        supplied = auth.extract_token(request.headers, request.query_params)
        if not auth.token_ok(supplied, session_token):
            return JSONResponse(status_code=401, content={"error": {"code": "unauthorized"}})
        try:
            response = await call_next(request)
        except Exception as e:  # noqa: BLE001
            msg = f"{type(e).__name__}: {str(e)[:300]}"
            log.note(f"{request.method} {request.url.path} crashed: {msg}", "ERROR")
            return JSONResponse(
                status_code=500,
                content={
                    "detail": "The agent host hit an internal error. " + log.redact(msg),
                    "error": {"code": "internal", "message": log.redact(msg)},
                },
            )
        if response.status_code in _CLOUDFLARE_HIJACKED:
            log.note(f"{request.method} {request.url.path} produced HTTP {response.status_code}; sent as 424", "ERROR")
            return JSONResponse(
                status_code=424,
                content={
                    "detail": f"The agent host could not complete the request (upstream status {response.status_code}).",
                    "error": {"code": "upstream", "message": "upstream failure"},
                },
            )
        if response.status_code >= 500:
            log.note(f"{request.method} {request.url.path} -> HTTP {response.status_code}", "ERROR")
        return response

    app.add_middleware(BaseHTTPMiddleware, dispatch=auth_middleware)
    return app
