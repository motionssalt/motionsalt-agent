"""Process-state snapshot for the Colab cell. Works with no app connected: everything here is local."""
import socket
import time


def _listening(port):
    try:
        with socket.create_connection(("127.0.0.1", int(port)), timeout=1.5):
            return True
    except OSError:
        return False


def snapshot(*, holder, port, tunnel=None, app=None, log=None, checks=(), registry_pids=(), redact=lambda x: x, tail=40):
    """Return plain text describing server thread, port, tunnel process, checks and the recent backend log."""
    th = holder.get("thread")
    srv = holder.get("server")
    rows = [
        f"time: {time.strftime('%H:%M:%S')}",
        f"web server thread alive: {bool(th and th.is_alive())}  started: {bool(srv and getattr(srv, 'started', False))}"
        f"  should_exit: {bool(srv and getattr(srv, 'should_exit', False))}",
        f"port {port} accepting connections: {_listening(port)}",
        f"web server restarts: {getattr(getattr(app, 'state', None), 'restarts', 0)}",
    ]
    if tunnel is not None:
        try:
            alive = bool(tunnel.alive())
        except Exception:  # noqa: BLE001
            alive = False
        rows.append(f"tunnel: {getattr(tunnel, 'provider', '?')} alive: {alive}")
        try:
            for line in list(tunnel.tail())[-6:]:
                rows.append(f"  tunnel> {line}")
        except Exception:  # noqa: BLE001
            pass
    else:
        rows.append("tunnel: not open")
    if registry_pids:
        rows.append("tunnel pids: " + ", ".join(str(p) for p in registry_pids))
    if checks:
        rows.append("self-checks:")
        rows.extend(f"  {c}" for c in checks)
    if log is not None:
        if log.last_error:
            rows.append("last error: " + log.last_error)
        rows.append("--- backend log (latest) ---")
        rows.append(log.text(tail) or "(empty)")
    return redact("\n".join(rows))
