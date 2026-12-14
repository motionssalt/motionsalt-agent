"""Colab entrypoint: installs agy, launches FastAPI server + tunnel, displays .msa-card."""

import socket
import threading
import time
import uuid

import uvicorn

from . import auth, connection, pairing_card, tunnel, tunnel_bin
from .runner import AgentSessionManager, ensure_agy_installed
from .server import create_app


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def run(display_card, boot=None, started=None):
    t0 = started or time.monotonic()
    display_card(pairing_card.progress_card(2, time.monotonic() - t0))

    try:
        agy_bin = ensure_agy_installed()
    except Exception as exc:
        display_card(pairing_card.failure_card("Could not install Antigravity CLI", str(exc)[:300]))
        return

    token = auth.new_token()
    session_id = uuid.uuid4().hex[:12]
    manager = AgentSessionManager(agy_bin=agy_bin)
    stop_event = threading.Event()
    manager._shutdown_cb = stop_event.set

    app = create_app(manager, session_token=token, session_id=session_id)
    port = _free_port()
    config = uvicorn.Config(app, host="127.0.0.1", port=port, log_level="warning", ws="websockets")
    server = uvicorn.Server(config)
    srv_thread = threading.Thread(target=server.run, daemon=True, name="msa-uvicorn")
    srv_thread.start()

    for _ in range(50):
        if server.started:
            break
        time.sleep(0.1)

    cf_bin, cf_err = None, None
    try:
        cf_bin, _ = tunnel_bin.ensure_cloudflared()
    except Exception as exc:
        cf_err = str(exc)

    display_card(pairing_card.progress_card(3, time.monotonic() - t0))
    tun = None
    try:
        def _on_status(st):
            if st.get("phase") == "opening":
                prov = st.get("provider", "tunnel")
                att = st.get("attempt", 1)
                of = st.get("of", 1)
                display_card(pairing_card.progress_card(3, time.monotonic() - t0, note=f"Trying {prov} ({att}/{of})..."))

        tun = tunnel.open_tunnel(
            port,
            binary=cf_bin,
            binary_error=cf_err,
            redact=tunnel.Redactor([token]),
            registry=tunnel.Registry("/tmp/msa-tunnel"),
            on_status=_on_status,
        )
        code = connection.encode_code(tun.url, token, session_id)
        display_card(pairing_card.connected_card(code, tun.label or tun.provider))
        while not stop_event.is_set() and tun.alive():
            stop_event.wait(2.0)
        display_card(pairing_card.stopped_card("The session ended or the tunnel closed."))
    except KeyboardInterrupt:
        display_card(pairing_card.stopped_card())
    except Exception as exc:
        diag = str(getattr(exc, "detail", "") or exc)
        display_card(pairing_card.failure_card("Tunnel could not be opened", str(exc)[:300], diag))
    finally:
        if tun:
            try:
                tun.close()
            except Exception:
                pass
        server.should_exit = True
