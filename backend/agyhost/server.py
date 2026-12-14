"""FastAPI HTTP + WebSocket server for MOTIONSALT Agent."""

import asyncio
import time
from typing import Optional

from fastapi import FastAPI, File, HTTPException, Request, UploadFile, WebSocket, WebSocketDisconnect
from fastapi.responses import FileResponse, JSONResponse
from pydantic import BaseModel

from . import auth
from .diaglog import LogBuffer
from .github_store import GitHubError, PublicRepoRefused
from .runner import AgentSessionManager, agy_version


class SessionInitReq(BaseModel):
    github_pat: str
    account_id: str
    data_repo: str = "motionssalt/motionsalt-agent-data"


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


def create_app(manager: AgentSessionManager, session_token: str, session_id: str = "local",
               log: Optional[LogBuffer] = None) -> FastAPI:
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

    return app
