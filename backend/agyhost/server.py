"""FastAPI HTTP + WebSocket server for MOTIONSALT Agent."""

import asyncio
import time
import zlib
from typing import Optional

from fastapi import FastAPI, File, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse, StreamingResponse
from pydantic import BaseModel

from . import auth
from .diaglog import LogBuffer
from .github_store import GitHubError, PublicRepoRefused
from .runner import AgentSessionManager, agy_version
from . import termfiles
from .termstate import open_terminal_session
from .terminal import TerminalManager, clamp_size


class SessionInitReq(BaseModel):
    github_pat: str
    account_id: str
    data_repo: str = "motionssalt/motionsalt-agent-data"
    run_without_asking: bool = True
    agent: str = "agy"
    teammate: str = ""
    runtime_id: str = ""
    theme: Optional[str] = None


class TermConfigReq(BaseModel):
    run_without_asking: Optional[bool] = None
    agent: Optional[str] = None
    theme: Optional[str] = None


class ProviderTestReq(BaseModel):
    provider_id: str
    api_key: str


class TermKeysReq(BaseModel):
    keys: dict[str, str] = {}


class LoginSubmitReq(BaseModel):
    code: str


class CreateChatReq(BaseModel):
    title: str = "New chat"
    model: str = ""


class RenameChatReq(BaseModel):
    title: str


class SetModelReq(BaseModel):
    model: str


class TurnReq(BaseModel):
    text: str
    model: Optional[str] = None
    attachments: Optional[list[str]] = None


class PermissionReq(BaseModel):
    id: str
    option_id: Optional[str] = None
    option_name: str = ""


# Cloudflare replaces origin 502/504 (and 52x) responses with its own HTML page that says
# "The origin web server returned an invalid or incomplete response". Our backend therefore never
# emits those statuses: upstream failures use 424 (Failed Dependency) with a JSON body.
_CLOUDFLARE_HIJACKED = {502, 504} | set(range(520, 530))


class TermStartReq(BaseModel):
    cols: int = 80
    rows: int = 24
    restart: bool = False
    agent: Optional[str] = None


def create_app(manager: AgentSessionManager, session_token: str, session_id: str = "local",
               log: Optional[LogBuffer] = None, terminal: Optional[TerminalManager] = None) -> FastAPI:
    app = FastAPI(title="MOTIONSALT Agent Host", docs_url=None, redoc_url=None)
    started_at = time.monotonic()
    log = log or LogBuffer()
    app.state.log = log
    app.state.restarts = 0
    version_cache = {"v": None}

    @app.middleware("http")
    async def auth_middleware(request: Request, call_next):
        supplied = auth.extract_token(request.headers, request.query_params)
        if not auth.token_ok(supplied, session_token):
            return JSONResponse(status_code=401, content={"error": {"code": "unauthorized"}})
        try:
            response = await call_next(request)
        except Exception as e:  # noqa: BLE001
            msg = f"{type(e).__name__}: {str(e)[:300]}"
            log.note(f"{request.method} {request.url.path} crashed: {msg}", "ERROR")
            return JSONResponse(status_code=500, content={
                "detail": "The agent host hit an internal error. " + log.redact(msg),
                "error": {"code": "internal", "message": log.redact(msg)}})
        if response.status_code in _CLOUDFLARE_HIJACKED:
            log.note(f"{request.method} {request.url.path} produced HTTP {response.status_code}; sent as 424", "ERROR")
            return JSONResponse(status_code=424, content={
                "detail": f"The agent host could not complete the request (upstream status {response.status_code}).",
                "error": {"code": "upstream", "message": "upstream failure"}})
        if response.status_code >= 500:
            log.note(f"{request.method} {request.url.path} -> HTTP {response.status_code}", "ERROR")
        return response

    @app.get("/api/v1/health")
    async def health():
        if version_cache["v"] in (None, "unknown"):
            version_cache["v"] = await asyncio.to_thread(agy_version, manager.agy_bin, manager.env())
        return {
            "ok": True,
            "session_id": session_id,
            "uptime_s": round(time.monotonic() - started_at, 1),
            "agy_version": version_cache["v"],
            "restarts": app.state.restarts,
            "last_error": log.last_error,
        }

    @app.get("/api/v1/log")
    async def get_log(lines: int = 200):
        return {"log": log.text(max(10, min(lines, 400))), "last_error": log.last_error}

    @app.post("/api/v1/session/init")
    async def session_init(req: SessionInitReq):
        log.add_secret(req.github_pat.strip())
        if req.theme is not None:
            from . import agentcfg
            manager.theme = agentcfg.normalize_theme(req.theme)
            await asyncio.to_thread(agentcfg.apply_opencode_theme, manager.home_dir, manager.theme)
        try:
            return await manager.init_session(req.github_pat, req.account_id, req.data_repo)
        except PublicRepoRefused as e:
            raise HTTPException(status_code=400, detail=str(e))
        except GitHubError as e:
            log.note(f"session/init GitHub error: {e}", "ERROR")
            raise HTTPException(status_code=424, detail=f"Could not reach your data repository: {log.redact(str(e))}")
        except Exception as e:
            log.note(f"session/init failed: {type(e).__name__}: {e}", "ERROR")
            raise HTTPException(status_code=400, detail=log.redact(str(e)))

    @app.post("/api/v1/auth/login/start")
    async def login_start():
        try:
            url = await manager.start_login()
            return {"url": url}
        except Exception as e:
            raise HTTPException(status_code=500, detail=str(e))

    @app.post("/api/v1/auth/login/submit")
    async def login_submit(req: LoginSubmitReq):
        try:
            return await manager.submit_login(req.code)
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/auth/logout")
    async def auth_logout():
        await manager.logout()
        return {"ok": True}

    @app.get("/api/v1/models")
    async def list_models(refresh: bool = False):
        return {"models": await manager.list_models(refresh=refresh)}

    @app.get("/api/v1/chats")
    async def list_chats():
        try:
            return {"chats": await asyncio.to_thread(manager.list_chats)}
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/chats")
    async def create_chat(req: CreateChatReq):
        try:
            return await manager.create_chat(title=req.title, model=req.model)
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/chats/{chat_id}/open")
    async def open_chat(chat_id: str):
        try:
            return await manager.open_chat(chat_id)
        except KeyError as e:
            raise HTTPException(status_code=404, detail=str(e))
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.patch("/api/v1/chats/{chat_id}")
    async def rename_chat(chat_id: str, req: RenameChatReq):
        ok = await manager.rename_chat(chat_id, req.title)
        if not ok:
            raise HTTPException(status_code=404, detail="Chat not found")
        return {"ok": True}

    @app.delete("/api/v1/chats/{chat_id}")
    async def delete_chat(chat_id: str):
        await manager.delete_chat(chat_id)
        return {"ok": True}

    @app.post("/api/v1/chats/{chat_id}/model")
    async def set_model(chat_id: str, req: SetModelReq):
        try:
            await manager.set_model(chat_id, req.model)
            return {"ok": True, "model": req.model}
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/chats/{chat_id}/attachments")
    async def upload_attachment(chat_id: str, file: UploadFile = File(...)):
        data = await file.read()
        if len(data) > 100 * 1024 * 1024:
            raise HTTPException(status_code=413, detail="Attachment exceeds 100 MB")
        name = await manager.save_attachment(chat_id, file.filename or "attachment", data)
        return {"ok": True, "name": name, "size": len(data)}

    @app.post("/api/v1/chats/{chat_id}/turn")
    async def start_turn(chat_id: str, req: TurnReq):
        try:
            await manager.start_turn(chat_id, req.text, model=req.model, attachments=req.attachments)
            return {"ok": True}
        except Exception as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/chats/{chat_id}/stop")
    async def stop_turn(chat_id: str):
        ok = await manager.stop_turn(chat_id)
        return {"ok": ok}

    @app.post("/api/v1/chats/{chat_id}/permission")
    async def answer_permission(chat_id: str, req: PermissionReq):
        ok = await manager.resolve_permission(chat_id, req.id, req.option_id, req.option_name)
        if not ok:
            raise HTTPException(status_code=404, detail="No matching pending permission")
        return {"ok": True}

    @app.get("/api/v1/chats/{chat_id}/files")
    async def list_files(chat_id: str):
        return {"files": manager.list_workspace_files(chat_id)}

    @app.get("/api/v1/chats/{chat_id}/files/download")
    async def download_file(chat_id: str, path: str):
        try:
            target = manager.resolve_workspace_file(chat_id, path)
            return FileResponse(path=str(target), filename=target.name)
        except ValueError as e:
            raise HTTPException(status_code=400, detail=str(e))
        except FileNotFoundError:
            raise HTTPException(status_code=404, detail="File not found")

    @app.post("/api/v1/session/shutdown")
    async def session_shutdown():
        asyncio.create_task(manager.shutdown())
        return {"ok": True}

    @app.websocket("/api/v1/ws")
    async def ws_events(websocket: WebSocket):
        supplied = auth.extract_token(websocket.headers, websocket.query_params)
        if not auth.token_ok(supplied, session_token):
            await websocket.close(code=4401)
            return
        await websocket.accept()
        q = manager.subscribe()
        try:
            while True:
                try:
                    ev = await asyncio.wait_for(q.get(), timeout=15.0)
                    await websocket.send_json(ev)
                except asyncio.TimeoutError:
                    await websocket.send_json({"t": "ping"})
        except WebSocketDisconnect:
            pass
        finally:
            manager.unsubscribe(q)

    # ---- terminal mode ---------------------------------------------------------------------
    def _need_term() -> TerminalManager:
        if terminal is None:
            raise HTTPException(status_code=503, detail="Terminal mode is not enabled on this host.")
        return terminal

    @app.get("/api/v1/term/status")
    def _model_info() -> dict:
        from . import agentcfg
        flm = getattr(manager, "freellm", None)
        routed = ""
        routed_at = 0.0
        if flm is not None:
            st = flm.status()
            routed = str(st.get("last_routed_via") or "")
            routed_at = float(st.get("last_routed_at") or 0.0)
        return {
            "agent": getattr(manager, "selected_agent", "agy"),
            "theme": getattr(manager, "theme", "dark"),
            "routed_via": routed,
            "routed_at": routed_at,
            "agy_model": agentcfg.read_agy_model(manager.home_dir) if hasattr(manager, "home_dir") else "",
        }

    @app.get("/api/v1/term/history")
    async def term_history(lines: int = 2000):
        tm = _need_term()
        hist = await asyncio.to_thread(tm.capture_history, lines)
        return {"lines": hist, "tmux": tm.uses_tmux}

    async def term_status():
        return {**_model_info(), **_need_term().status()}

    @app.post("/api/v1/term/start")
    async def term_start(req: TermStartReq):
        from . import opencode
        tm = _need_term()
        if req.agent is not None:
            try:
                manager.selected_agent = opencode.normalize_agent(req.agent)
            except ValueError as e:
                raise HTTPException(status_code=400, detail=str(e))
        try:
            if req.restart:
                await tm.restart(req.cols, req.rows)
            else:
                await tm.ensure(req.cols, req.rows)
        except Exception as e:  # noqa: BLE001
            log.note(f"term/start failed: {type(e).__name__}: {e}", "ERROR")
            raise HTTPException(status_code=424, detail=log.redact(f"Could not start the terminal: {e}"))
        return {"ok": True, "agent": getattr(manager, "selected_agent", "agy"), **tm.status()}

    @app.post("/api/v1/term/stop")
    async def term_stop():
        await _need_term().stop()
        return {"ok": True}

    # -- account state (credentials, conversations, working folder) ---------------------------
    @app.post("/api/v1/term/session")
    async def term_session(req: SessionInitReq):
        tm = _need_term()
        log.add_secret(req.github_pat.strip())
        try:
            return await open_terminal_session(
                manager, req.github_pat, req.account_id, req.data_repo, tm.cwd,
                log=log.note, run_without_asking=req.run_without_asking, agent=req.agent,
                teammate=req.teammate, runtime_id=req.runtime_id,
            )
        except PublicRepoRefused as e:
            raise HTTPException(status_code=400, detail=str(e))
        except GitHubError as e:
            log.note(f"term/session GitHub error: {e}", "ERROR")
            raise HTTPException(status_code=424, detail=f"Could not reach your data repository: {log.redact(str(e))}")
        except Exception as e:  # noqa: BLE001
            log.note(f"term/session failed: {type(e).__name__}: {e}", "ERROR")
            raise HTTPException(status_code=400, detail=log.redact(str(e)))

    @app.post("/api/v1/term/config")
    async def term_config(req: TermConfigReq):
        _need_term()
        from . import agentcfg, opencode
        if req.agent is not None:
            try:
                manager.selected_agent = opencode.normalize_agent(req.agent)
            except ValueError as e:
                raise HTTPException(status_code=400, detail=str(e))
        st = getattr(manager, "term_state", None)
        run_free = bool(req.run_without_asking) if req.run_without_asking is not None else (
            st.run_without_asking if st else True
        )
        if st is not None:
            merged = await st.set_run_without_asking(run_free)
        else:
            merged = await asyncio.to_thread(agentcfg.merge_agy_settings, manager.home_dir, run_free)
        if req.theme is not None:
            manager.theme = agentcfg.normalize_theme(req.theme)
            await asyncio.to_thread(agentcfg.apply_opencode_theme, manager.home_dir, manager.theme)
            if getattr(manager, "selected_agent", "agy") == "opencode":
                await asyncio.to_thread(opencode.reload_config_best_effort, getattr(manager, "opencode_bin", None))
        return {
            "ok": True,
            "agent": getattr(manager, "selected_agent", "agy"),
            "theme": getattr(manager, "theme", "dark"),
            "run_without_asking": run_free,
            "toolPermission": merged.get("toolPermission"),
        }

    @app.post("/api/v1/providers/test")
    async def providers_test(req: ProviderTestReq):
        from . import providers
        if req.api_key:
            log.add_secret(req.api_key.strip())
        ok, message = await asyncio.to_thread(providers.test_provider_key, req.provider_id, req.api_key)
        return {"ok": ok, "message": log.redact(message)}

    @app.post("/api/v1/term/keys")
    async def term_keys(req: TermKeysReq):
        from .providers import ALLOWED_IDS
        clean = {}
        for k, v in (req.keys or {}).items():
            if k in ALLOWED_IDS and isinstance(v, str) and v.strip():
                val = v.strip()
                log.add_secret(val)
                clean[k] = val
        setattr(manager, "provider_keys", clean)
        flm = getattr(manager, "freellm", None)
        if flm is not None:
            try:
                await asyncio.to_thread(flm.sync_keys, clean)
            except Exception as exc:  # noqa: BLE001
                log.note(f"FreeLLMAPI key sync failed: {type(exc).__name__}: {log.redact(str(exc))}", "ERROR")
        loader = getattr(manager, "on_provider_keys_updated", None)
        if loader is not None:
            await loader(clean)
        return {"ok": True, "count": len(clean)}

    @app.get("/api/v1/freellm/status")
    async def freellm_status():
        flm = getattr(manager, "freellm", None)
        if flm is None:
            return {"running": False, "providers": sorted(getattr(manager, "provider_keys", {}).keys()),
                    "last_routed_via": "", "last_routed_at": 0.0}
        return flm.status()

    @app.get("/api/v1/term/persist")
    async def term_persist_status(refresh: bool = False):
        st = getattr(manager, "term_state", None)
        if st is None:
            return {"restored": {}, "last_saved": {}, "last_error": "", "has_credentials": False,
                    "workdir": _need_term().cwd, "enabled": False, "peers": [], "conflicts": [], "sync_rev": 0}
        try:
            await st.refresh_peers(min_age=0.0 if refresh else 8.0)
        except Exception:  # noqa: BLE001
            pass
        return st.status()

    @app.post("/api/v1/term/persist/save")
    async def term_persist_save():
        st = getattr(manager, "term_state", None)
        if not st:
            raise HTTPException(status_code=409, detail="No account session yet. Open the terminal from the app first.")
        saved = await st.save(force=True)
        return {"ok": True, "saved": saved, "status": st.status()}

    # -- files in the working folder ----------------------------------------------------------
    @app.post("/api/v1/term/upload")
    async def term_upload(file: UploadFile = File(...), type: bool = False):
        tm = _need_term()
        try:
            async def _chunks():
                while True:
                    c = await file.read(1024 * 1024)
                    if not c:
                        return
                    yield c
            data = bytearray()
            async for c in _chunks():
                data += c
                if len(data) > termfiles.MAX_UPLOAD:
                    raise HTTPException(status_code=413, detail="File is larger than 100 MB.")
            dest = await asyncio.to_thread(termfiles.save_upload, tm.cwd, file.filename or "upload", [bytes(data)])
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        typed = False
        if type and tm.session and tm.session.alive:
            tm.session.write((termfiles.quote_for_terminal(str(dest)) + " ").encode())
            typed = True
        return {"ok": True, "path": str(dest), "name": dest.name, "size": dest.stat().st_size, "typed": typed}

    @app.get("/api/v1/term/upload/status")
    async def term_upload_status(upload_id: str):
        tm = _need_term()
        try:
            offset = await asyncio.to_thread(termfiles.upload_status, tm.cwd, upload_id)
            return {"ok": True, "upload_id": upload_id, "offset": offset}
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))

    @app.post("/api/v1/term/upload/chunk")
    async def term_upload_chunk(
        request: Request,
        upload_id: str,
        filename: str,
        offset: int = 0,
        total: int = 0,
        type: bool = False,
    ):
        tm = _need_term()
        data = await request.body()
        try:
            received, dest = await asyncio.to_thread(
                termfiles.save_upload_chunk, tm.cwd, upload_id, filename, offset, total, data,
            )
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        except ValueError as e:
            code = 413 if "larger than" in str(e) else 409 if "exceeds" in str(e) else 400
            raise HTTPException(status_code=code, detail=str(e))
        if dest is None:
            return {"ok": True, "complete": False, "received": received}
        typed = False
        if type and tm.session and tm.session.alive:
            tm.session.write((termfiles.quote_for_terminal(str(dest)) + " ").encode())
            typed = True
        return {
            "ok": True,
            "complete": True,
            "received": received,
            "path": str(dest),
            "name": dest.name,
            "size": dest.stat().st_size,
            "typed": typed,
        }

    @app.get("/api/v1/term/files")
    async def term_files(path: str = ""):
        tm = _need_term()
        try:
            return await asyncio.to_thread(termfiles.list_dir, tm.cwd, path)
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        except FileNotFoundError:
            raise HTTPException(status_code=404, detail="Folder not found")

    @app.get("/api/v1/term/files/read")
    async def term_read_file(path: str):
        tm = _need_term()
        try:
            return await asyncio.to_thread(termfiles.read_preview, tm.cwd, path)
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        except FileNotFoundError:
            raise HTTPException(status_code=404, detail="File not found")

    @app.get("/api/v1/term/files/download")
    async def term_download(request: Request, path: str):
        from starlette.background import BackgroundTask
        import os as _os
        tm = _need_term()
        try:
            target = termfiles.resolve_inside(tm.cwd, path)
        except termfiles.PathEscape as e:
            raise HTTPException(status_code=400, detail=str(e))
        if not target.exists():
            raise HTTPException(status_code=404, detail="File not found")
        if target.is_dir():
            try:
                z = await asyncio.to_thread(termfiles.zip_dir, target)
            except ValueError as e:
                raise HTTPException(status_code=413, detail=str(e))
            return FileResponse(z, filename=target.name + ".zip", media_type="application/zip",
                                background=BackgroundTask(lambda: _os.path.exists(z) and _os.unlink(z)))
        size = target.stat().st_size
        range_hdr = request.headers.get("range")
        if range_hdr:
            rng = termfiles.parse_range_header(range_hdr, size)
            if rng is None:
                raise HTTPException(status_code=416, detail="Requested range not satisfiable",
                                    headers={"Content-Range": f"bytes */{size}"})
            start, end = rng
            length = end - start + 1

            def _iter_range():
                remaining = length
                with open(target, "rb") as f:
                    f.seek(start)
                    while remaining > 0:
                        chunk = f.read(min(256 * 1024, remaining))
                        if not chunk:
                            break
                        remaining -= len(chunk)
                        yield chunk

            return StreamingResponse(
                _iter_range(),
                status_code=206,
                media_type="application/octet-stream",
                headers={
                    "Accept-Ranges": "bytes",
                    "Content-Range": f"bytes {start}-{end}/{size}",
                    "Content-Length": str(length),
                    "Content-Disposition": f'attachment; filename="{target.name}"',
                },
            )
        return FileResponse(path=str(target), filename=target.name, headers={"Accept-Ranges": "bytes"})

    @app.websocket("/api/v1/term/ws")
    async def term_ws(websocket: WebSocket):
        supplied = auth.extract_token(websocket.headers, websocket.query_params)
        if not auth.token_ok(supplied, session_token) or terminal is None:
            await websocket.close(code=4401)
            return
        qp = websocket.query_params
        if qp.get("probe"):
            # Readiness probe: proves the WebSocket upgrade works end to end (tunnel included) without starting agy.
            await websocket.accept()
            await websocket.send_json({"t": "probe", "ok": True, "session_id": session_id})
            await websocket.close()
            return
        cols, rows = clamp_size(qp.get("cols"), qp.get("rows"))
        since = qp.get("since")
        since_n = int(since) if since and since.isdigit() else None
        use_zlib = qp.get("z") == "1"
        await websocket.accept()
        try:
            sess = await terminal.ensure(cols, rows)
        except Exception as e:  # noqa: BLE001
            log.note(f"term/ws could not start: {type(e).__name__}: {e}", "ERROR")
            await websocket.send_json({"t": "error", "message": log.redact(f"Could not start the terminal: {e}")})
            await websocket.close(code=1011)
            return
        if (cols, rows) != (sess.cols, sess.rows):
            sess.resize(cols, rows)
        q, replay, seq, partial = sess.subscribe(since_n)

        def _encode_out(payload: bytes) -> bytes:
            if not use_zlib:
                return payload
            if len(payload) >= 256:
                comp = zlib.compress(payload, 6)
                if len(comp) + 1 < len(payload):
                    return b"\x01" + comp
            return b"\x00" + payload

        await websocket.send_json({"t": "hello", "alive": sess.alive, "pid": sess.pid, "seq": seq,
                                   "replay_bytes": len(replay), "cols": sess.cols, "rows": sess.rows,
                                   "partial": partial, "tmux": terminal.uses_tmux, "z": use_zlib})
        if replay:
            await websocket.send_bytes(_encode_out(replay))
        last_model_sig = {"val": None}
        async def _maybe_send_model():
            info = _model_info()
            sig = (info["agent"], info["routed_via"], info["agy_model"])
            if sig != last_model_sig["val"]:
                last_model_sig["val"] = sig
                await websocket.send_json({
                    "t": "model",
                    "agent": info["agent"],
                    "routed_via": info["routed_via"],
                    "agy_model": info["agy_model"],
                })
        await _maybe_send_model()
        # A4: never trigger a full-screen redraw on incremental `since=` reconnects.

        async def pump_out():
            while True:
                try:
                    kind, val = await asyncio.wait_for(q.get(), timeout=15.0)
                except asyncio.TimeoutError:
                    await _maybe_send_model()
                    await websocket.send_json({"t": "ping"})
                    continue
                if kind == "data":
                    buf = bytearray(val)
                    pending_event = None
                    while len(buf) < 65536:
                        try:
                            nk, nv = q.get_nowait()
                        except asyncio.QueueEmpty:
                            break
                        if nk == "data":
                            buf += nv
                        else:
                            pending_event = (nk, nv)
                            break
                    await websocket.send_bytes(_encode_out(bytes(buf)))
                    await _maybe_send_model()
                    if pending_event is not None:
                        pk, pv = pending_event
                        if pk == "exit":
                            await websocket.send_json({"t": "exit", "code": pv})
                        else:
                            await websocket.send_json({"t": "overflow"})
                            return
                elif kind == "exit":
                    await websocket.send_json({"t": "exit", "code": val})
                else:
                    await websocket.send_json({"t": "overflow"})
                    return

        async def pump_in():
            import json as _json
            while True:
                msg = await websocket.receive()
                if msg.get("type") == "websocket.disconnect":
                    return
                if msg.get("bytes") is not None:
                    sess.write(msg["bytes"])
                    continue
                text = msg.get("text") or ""
                try:
                    obj = _json.loads(text)
                except ValueError:
                    continue
                t = obj.get("t")
                if t == "in":
                    msg_id = obj.get("id")
                    raw_d = str(obj.get("d", "")).encode("utf-8")
                    enter = bool(obj.get("enter", False))
                    if msg_id is not None and str(msg_id):
                        mid = str(msg_id)
                        sess.write_with_id(mid, raw_d, enter=enter)
                        await websocket.send_json({"t": "ack", "id": mid})
                    else:
                        sess.write(raw_d)
                elif t == "resize":
                    c, r = clamp_size(obj.get("cols"), obj.get("rows"))
                    if (c, r) != (sess.cols, sess.rows):
                        sess.resize(c, r)
                elif t == "ping":
                    pong = {"t": "pong"}
                    if "ts" in obj:
                        pong["ts"] = obj["ts"]
                    await websocket.send_json(pong)

        tasks = [asyncio.create_task(pump_out()), asyncio.create_task(pump_in())]
        try:
            await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        except WebSocketDisconnect:
            pass
        finally:
            for t in tasks:
                t.cancel()
            sess.unsubscribe(q)
            try:
                await websocket.close()
            except Exception:  # noqa: BLE001
                pass

    return app
