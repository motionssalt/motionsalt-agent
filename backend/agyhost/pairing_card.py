"""HTML connection card rendered in Colab output cell (.msa-card) for the Android app."""

import html
import urllib.parse

STEPS = [
    "Download backend",
    "Install packages",
    "Install Antigravity CLI",
    "Open secure tunnel",
]

_STYLE = """<style>
.msa-card{font-family:system-ui,-apple-system,sans-serif;background:#10151E;color:#E7ECF3;border:1px solid #2B3648;border-radius:16px;padding:18px;max-width:560px;line-height:1.45}
.msa-card h2{margin:0 0 6px;font-size:1.15rem;color:#E7ECF3}
.msa-card p{margin:0 0 12px;color:#9AA8BC}
.msa-card .msa-brand{font-weight:700;font-size:.85rem;letter-spacing:.04em;color:#28C3B9;margin-bottom:8px}
.msa-card ol{margin:8px 0 0;padding:0;list-style:none;display:grid;gap:6px}
.msa-card li{display:flex;justify-content:space-between;background:#18202D;border-radius:10px;padding:8px 12px;font-size:.9rem}
.msa-card li[data-active]{border:1px solid #28C3B9}
.msa-card .msa-btn{display:inline-block;background:#28C3B9;color:#002724;font-weight:600;text-decoration:none;border:0;border-radius:10px;padding:10px 16px;cursor:pointer;font-size:.95rem}
.msa-card input{width:100%;box-sizing:border-box;background:#0A0E14;color:#E7ECF3;border:1px solid #2B3648;border-radius:10px;padding:10px;font-family:monospace;font-size:.82rem;margin:8px 0}
.msa-card .msa-note{background:#18202D;border-radius:10px;padding:10px 12px;font-size:.88rem;color:#E7ECF3}
.msa-card textarea{width:100%;min-height:110px;background:#0A0E14;color:#9AA8BC;border:1px solid #2B3648;border-radius:10px;padding:8px;font-family:monospace;font-size:.78rem}
</style>"""


def _card(state: str, body: str) -> str:
    return f'{_STYLE}<section class="msa-card" data-state="{html.escape(state)}" aria-live="polite"><div class="msa-brand">MOTIONSALT AGENT</div>{body}</section>'


def progress_card(step: int, elapsed: float = 0.0, note: str = "") -> str:
    rows = []
    for i, name in enumerate(STEPS):
        status = "Done" if i < step else f"Running ({elapsed:.1f}s)" if i == step else "Waiting"
        attr = ' data-active="true"' if i == step else ""
        rows.append(f"<li{attr}><span>{html.escape(name)}</span><small>{html.escape(status)}</small></li>")
    note_html = f'<p class="msa-note">{html.escape(note)}</p>' if note else ""
    state = "connecting" if step == 3 else "starting"
    return _card(state, f"<h2>Starting MOTIONSALT Agent</h2><p>Keep this cell running while you chat in the app.</p>{note_html}<ol>{''.join(rows)}</ol>")


def connected_card(code: str, provider_label: str = "Cloudflare tunnel") -> str:
    q = urllib.parse.quote(code, safe="")
    href = f"motionsalt-agent://connect?code={q}"
    esc_code = html.escape(code)
    return _card(
        "connected",
        f'<h2>Connected</h2>'
        f'<p>Ready via {html.escape(provider_label)}. Return to the MOTIONSALT Agent app, or tap Continue below.</p>'
        f'<a class="msa-btn" href="{html.escape(href)}">Continue to App</a>'
        f'<input aria-label="Connection code" readonly value="{esc_code}" onclick="this.select()" />',
    )


def failure_card(headline: str, detail: str, diagnostics: str = "") -> str:
    diag = f'<details><summary>Diagnostics</summary><textarea readonly>{html.escape(diagnostics)}</textarea></details>' if diagnostics else ""
    return _card("failed", f"<h2>{html.escape(headline)}</h2><p>{html.escape(detail)}</p>{diag}")


def stopped_card(message: str = "Session stopped. Run the cell again to start a new session.") -> str:
    return _card("stopped", f"<h2>Session stopped</h2><p>{html.escape(message)}</p>")
