"""Colab entrypoint: installs agy, launches FastAPI server + tunnel, displays .msa-card."""

import os
import platform
import socket
import sys
import tempfile
import threading
import time
import uuid

import uvicorn

from . import auth, connection, diaglog, freellm, pairing_card, selfcheck, statuspanel, tunnel, tunnel_bin
from .runner import AgentSessionManager, ensure_agy_installed
from .terminal import TerminalManager, agy_terminal_env, default_workdir
from .server import create_app
from .supervisor import Supervisor
from .tunnel_diag import Redactor, TunnelFailure, format_probe, probe_network


# cloudflared keeps connections to this server in a pool for up to ~90s; uvicorn's default of 5s closes them
# first, and the next request that reuses a closed one comes back as Cloudflare's "invalid or incomplete response".
KEEP_ALIVE_S = 120


def _free_port() -> int:
    with socket.socket(socket.AF_INET, socket.SOCK_STREAM) as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


def _usable_dir(preferred: str, fallback_prefix: str = "msa-tunnel-") -> str:
    try:
        os.makedirs(preferred, exist_ok=True)
        probe = os.path.join(preferred, f".msa-write-{os.getpid()}")
        with open(probe, "w") as f:
            f.write("ok")
        os.remove(probe)
        return preferred
    except OSError:
        return tempfile.mkdtemp(prefix=fallback_prefix)


def _format_diagnostics(redact, headline: str, exc: Exception, attempts=(), probe_lines=()) -> str:
    rows = [
        "MOTIONSALT Agent tunnel diagnostics",
        f"python: {sys.version.split()[0]}  platform: {platform.system()} {platform.machine()}",
        f"result: {headline}",
    ]
    kind = getattr(exc, "kind", None)
    if kind:
        rows.append(f"kind: {kind}")
    if attempts:
        rows.append("attempts:")
        for i, a in enumerate(attempts, 1):
            last = (a.detail.splitlines() or [""])[-1][:200] if a.detail else ""
            code = f", exit code {a.exit_code}" if a.exit_code is not None else ""
            rows.append(
                f"  {i}. {a.label} ({a.provider}): {a.kind} after {a.seconds:.1f}s{code}"
                f"{' (address announced)' if a.url_announced else ''} - {last}"
            )
            if a.detail:
                for line in a.detail.splitlines()[-6:]:
                    rows.append(f"     | {line}")
    if probe_lines:
        rows.append("network probe:")
        rows.extend(f"  {line}" for line in probe_lines)
    detail = str(getattr(exc, "detail", "") or "")
    if detail and not attempts:
        rows.append(f"detail: {detail}")
    return redact("\n".join(rows))


def _default_terminal(manager, agy_bin, work_dir):
    from . import agentcfg, opencode
    cache = {}
    launch_state = {"env": None}

    def argv():
        run_free = getattr(getattr(manager, "term_state", None), "run_without_asking", True)
        theme = getattr(manager, "theme", "dark")
        if getattr(manager, "selected_agent", "agy") == "opencode":
            oc_argv, oc_env = opencode.prepare_launch(manager, run_without_asking=run_free, theme=theme)
            launch_state["env"] = oc_env
            return oc_argv
        launch_state["env"] = None
        agentcfg.merge_agy_settings(manager.home_dir, run_free)        # persistent auto-run, merged
        if "help" not in cache:
            cache["help"] = agentcfg.probe_agy_help(agy_bin, {**os.environ, **manager.env()})
        return agentcfg.agy_argv(agy_bin, run_free, cache["help"])

    def env():
        theme = getattr(manager, "theme", "dark")
        if getattr(manager, "selected_agent", "agy") == "opencode" and launch_state["env"] is not None:
            return agy_terminal_env({**launch_state["env"], "COLORFGBG": agentcfg.colorfgbg_for_theme(theme)},
                                    extra_allow=("FREELLM_UNIFIED_KEY",))
        return agy_terminal_env({**manager.env(), "COLORFGBG": agentcfg.colorfgbg_for_theme(theme)})

    return TerminalManager(
        argv,
        env,
        default_workdir(manager.workspaces_root),
        state_dir=os.path.join(work_dir, "term"),
    )


def run(
    display_card,
    boot=None,
    started=None,
    *,
    state_dir="/tmp/msa-tunnel",
    wait=True,
    timeouts=None,
    opener=None,
    ensure_binary=None,
    probe=None,
    agy_installer=None,
    manager_factory=None,
    terminal_factory=None,
    supervisor_poll=2.0,
    update_panel=None,
    idle_recheck=7.0,
    public_attempts=8,
    public_delay=4.0,
    panel_every=10.0,
):
    t0 = started or time.monotonic()
    work_dir = _usable_dir(str(state_dir))
    registry = tunnel.Registry(work_dir)
    registry.kill_stale()

    display_card(pairing_card.progress_card(1, time.monotonic() - t0))
    try:
        agy_bin = (agy_installer or ensure_agy_installed)()
    except Exception as exc:
        display_card(pairing_card.failure_card("Could not install Antigravity CLI", str(exc)[:300]))
        return

    token = auth.new_token()
    session_id = uuid.uuid4().hex[:12]
    redact = Redactor([token])
    manager = (manager_factory or (lambda b: AgentSessionManager(agy_bin=b)))(agy_bin)
    stop_event = threading.Event()
    manager._shutdown_cb = stop_event.set
    log = diaglog.attach(diaglog.LogBuffer([token]))
    flm = freellm.FreeLLMService(
        state_dir=os.path.join(work_dir, "freellm-state"),
        log=log.note,
        add_secret=log.add_secret,
    )
    manager.freellm = flm
    def _prewarm_freellm():
        try:
            flm.ensure_built()
            keys = getattr(manager, "provider_keys", None) or {}
            if keys and not flm.running:
                flm.start(keys)
        except Exception as exc:  # noqa: BLE001
            log.note(f"FreeLLMAPI background build skipped: {type(exc).__name__}: {exc}", "INFO")
    threading.Thread(target=_prewarm_freellm, daemon=True, name="msa-freellm-prep").start()
    term = (terminal_factory or _default_terminal)(manager, agy_bin, work_dir)
    manager.terminal = term
    app = create_app(manager, session_token=token, session_id=session_id, log=log, terminal=term)

    display_card(pairing_card.progress_card(2, time.monotonic() - t0))
    port = _free_port()
    config = uvicorn.Config(
        app, host="127.0.0.1", port=port, log_level="info",
        ws="websockets", ws_per_message_deflate=True, timeout_keep_alive=KEEP_ALIVE_S,
    )
    server = uvicorn.Server(config)
    holder = {"server": server, "thread": None}

    def _serve():
        try:
            holder["server"].run()
        except BaseException as exc:  # noqa: BLE001
            log.note(f"web server stopped: {type(exc).__name__}: {exc}", "ERROR")

    def _start_server(srv):
        holder["server"] = srv
        th = threading.Thread(target=_serve, daemon=True, name="msa-uvicorn")
        holder["thread"] = th
        th.start()
        for _ in range(100):
            if srv.started:
                return True
            time.sleep(0.1)
        return bool(srv.started)

    if not _start_server(server):
        log.note("web server did not start within 10s", "ERROR")
        display_card(pairing_card.failure_card("The agent host could not start", log.last_error or "web server did not start", log.text()))
        return

    def _watch_server():
        """Restart the web server on the same port if it dies; the reason stays in the log."""
        th = holder["thread"]
        if th is not None and th.is_alive() and not holder["server"].should_exit:
            return
        if stop_event.is_set():
            return
        log.note("web server is not running; restarting", "ERROR")
        fresh = uvicorn.Server(uvicorn.Config(
            app, host="127.0.0.1", port=port, log_level="info",
            ws="websockets", ws_per_message_deflate=True, timeout_keep_alive=KEEP_ALIVE_S,
        ))
        if _start_server(fresh):
            app.state.restarts += 1
            log.note(f"web server restarted (restart #{app.state.restarts})")
        else:
            log.note("web server restart failed", "ERROR")

    checks: list[str] = []
    current = {"tunnel": None}

    def _panel_text():
        try:
            return statuspanel.snapshot(holder=holder, port=port, tunnel=current.get("tunnel"), app=app, log=log,
                                        checks=checks, redact=redact)
        except Exception as exc:  # noqa: BLE001
            return redact(f"status unavailable: {type(exc).__name__}: {exc}")

    def _push_panel():
        if update_panel is None:
            return
        try:
            update_panel(pairing_card.panel_card(_panel_text()))
        except Exception:  # noqa: BLE001
            pass

    ok_local, local_problems = selfcheck.check_local(port, token, session_id)
    if not ok_local:
        checks.append("FAIL local port: " + "; ".join(local_problems))
        log.note("local self-check failed: " + "; ".join(local_problems), "ERROR")
        display_card(pairing_card.failure_card("The agent host does not answer on this runtime", local_problems[0][:300], _panel_text(), redact=redact))
        holder["server"].should_exit = True
        return
    checks.append("ok  local port answers (health, loopback)")
    log.note("local self-check passed")
    _push_panel()

    cf_bin, cf_err = None, None
    try:
        cf_bin, _ = (ensure_binary or (lambda: tunnel_bin.ensure_cloudflared(cache_dir=work_dir)))()
    except Exception as exc:
        cf_err = str(exc)

    using_default_opener = opener is None
    opener = opener or tunnel.open_tunnel
    probe = probe or probe_network
    display_card(pairing_card.progress_card(3, time.monotonic() - t0))
    sup = None
    last_failures: list[str] = []
    try:
        def _on_status(st):
            phase = st.get("phase")
            if phase == "attempt_failed":
                prov = st.get("provider", "tunnel")
                kind = str(st.get("kind", "failed")).replace("_", " ")
                last_failures.append(f"{prov}: {kind}")
            elif phase == "opening":
                prov = st.get("provider", "tunnel")
                att = st.get("attempt", 1)
                of = st.get("of", 1)
                prior = f" (previous: {'; '.join(last_failures[-2:])})" if last_failures else ""
                display_card(pairing_card.progress_card(3, time.monotonic() - t0, note=f"Trying {prov} ({att}/{of}){prior}..."))

        def _verify_ready(url, *, timeout=60, alive=lambda: True):
            ok_pub, why = tunnel.check_public(url, timeout=timeout, alive=alive)
            if not ok_pub:
                return False, why
            ok_b, probs_b = selfcheck.check_backend_with_retry(url, token, session_id, attempts=3, delay=2.0)
            if not ok_b:
                return False, "; ".join(probs_b)
            ok_w, probs_w = selfcheck.check_ws_with_retry(url, token, session_id, attempts=2, delay=2.0)
            if not ok_w:
                return False, "; ".join(probs_w)
            return True, why

        open_kw = dict(
            binary=cf_bin,
            binary_error=cf_err,
            timeouts=timeouts,
            redact=redact,
            registry=registry,
            on_status=_on_status,
        )
        if using_default_opener:
            open_kw["verify"] = _verify_ready
        tun = opener(port, **open_kw)
        current["tunnel"] = tun
        display_card(pairing_card.progress_card(3, time.monotonic() - t0, note="Checking the public address..."))
        ok, problems = selfcheck.check_backend_with_retry(tun.url, token, session_id, attempts=public_attempts, delay=public_delay)
        if not ok:
            checks.append("FAIL public address: " + "; ".join(problems))
            log.note("readiness check through tunnel failed: " + "; ".join(problems), "ERROR")
            raise RuntimeError("The tunnel opened but the agent host did not answer correctly: " + "; ".join(problems)[:240])
        checks.append(f"ok  public address answers via {tun.provider}")
        display_card(pairing_card.progress_card(3, time.monotonic() - t0, note="Checking the terminal connection (WebSocket)..."))
        ok_ws, ws_problems = selfcheck.check_ws_with_retry(tun.url, token, session_id)
        if not ok_ws:
            checks.append("FAIL websocket: " + "; ".join(ws_problems))
            log.note("websocket check through tunnel failed: " + "; ".join(ws_problems), "ERROR")
            raise RuntimeError("The tunnel answers web requests but not the live terminal connection: " + "; ".join(ws_problems)[:240])
        checks.append(f"ok  terminal WebSocket works via {tun.provider}")
        if idle_recheck:
            display_card(pairing_card.progress_card(3, time.monotonic() - t0, note="Re-checking after a pause (catches stale connections)..."))
            ok, problems = selfcheck.check_after_idle(tun.url, token, session_id, idle=idle_recheck)
            if not ok:
                checks.append("FAIL " + "; ".join(problems))
                log.note("idle re-check through tunnel failed: " + "; ".join(problems), "ERROR")
                raise RuntimeError("The public address stopped answering after a pause: " + "; ".join(problems)[:240])
            checks.append(f"ok  public address still answers after {idle_recheck:.0f}s idle")
        log.note(f"readiness check passed via {tun.provider}")
        code = connection.encode_code(tun.url, token, session_id)
        redact.add(code)
        log.add_secret(code)
        display_card(pairing_card.connected_card(code, tun.label or tun.provider))
        _push_panel()
        if not wait:
            return

        def _panel_loop():
            while not stop_event.wait(panel_every):
                _push_panel()

        if update_panel is not None:
            threading.Thread(target=_panel_loop, daemon=True, name="msa-panel").start()

        def _reopen():
            reopen_timeouts = tunnel.Timeouts(rounds=1) if not timeouts else timeouts
            return opener(
                port,
                binary=cf_bin,
                binary_error=cf_err,
                timeouts=reopen_timeouts,
                redact=redact,
                registry=registry,
                on_status=lambda _st: None,
            )

        def _announce(new_tun):
            current["tunnel"] = new_tun
            fresh = connection.encode_code(new_tun.url, token, session_id)
            display_card(
                pairing_card.connected_card(
                    fresh,
                    new_tun.label or new_tun.provider,
                    notice="Tunnel restarted with a fresh address. The app will reconnect automatically.",
                )
            )

        sup = Supervisor(tun, _reopen, on_new=_announce, poll_every=supervisor_poll)
        sup.start()

        while not stop_event.is_set():
            stop_event.wait(2.0)
            _watch_server()
        display_card(pairing_card.stopped_card("The session ended."))
    except KeyboardInterrupt:
        display_card(pairing_card.stopped_card())
    except TunnelFailure as exc:
        try:
            probe_lines = format_probe(probe())
        except Exception:
            probe_lines = ["network probe could not run."]
        diag = _format_diagnostics(redact, str(exc), exc, attempts=exc.attempts, probe_lines=probe_lines) + "\n\n" + _panel_text()
        display_card(
            pairing_card.failure_card(
                "Tunnel could not be opened",
                str(exc)[:300],
                diag,
                attempts=exc.attempts,
                probe_lines=probe_lines,
                redact=redact,
            )
        )
        _push_panel()
    except Exception as exc:
        diag = _format_diagnostics(redact, f"{type(exc).__name__}: {str(exc)[:200]}", exc) + "\n\n" + _panel_text()
        display_card(pairing_card.failure_card("The connection did not pass its checks", redact(str(exc)[:300]), diag, redact=redact))
        _push_panel()
    finally:
        stop_event.set()
        try:
            flm.stop()
        except Exception:
            pass
        if sup:
            try:
                if not sup.stop():
                    tunnel.kill_leftovers(work_dir)
            except Exception:
                pass
        active_tun = current.get("tunnel")
        if active_tun:
            try:
                active_tun.close()
            except Exception:
                pass
        holder["server"].should_exit = True
