"""HTML pairing and status cards rendered in the Colab notebook cell."""

import html

COPY = '<button type="button" class="msa-btn" onclick="var t=this.parentNode.querySelector(\'textarea\');t.focus();t.select();t.setSelectionRange(0,t.value.length);var ok=false;try{ok=document.execCommand(\'copy\')}catch(e){};if(!ok&&navigator.clipboard){navigator.clipboard.writeText(t.value).then(function(){this.textContent=\'Copied\'}.bind(this),function(){})}else{this.textContent=ok?\'Copied\':\'Select the text and copy it\'}">Copy log</button>'
import urllib.parse

STEPS = [
    "Download backend & packages",
    "Install or verify Antigravity CLI",
    "Start local API server",
    "Open secure tunnel",
]

_STYLE = """<style>
.msa-card{font-family:system-ui,-apple-system,Segoe UI,Roboto,sans-serif;background:#10151E;color:#E7ECF3;
border:1px solid #263142;border-radius:14px;padding:18px;max-width:560px;line-height:1.45}
.msa-card h2{margin:0 0 8px;font-size:1.15rem;color:#F3F7FC}
.msa-card p{margin:0 0 12px;color:#B8C4D4;font-size:.95rem}
.msa-card .msa-brand{font-size:.75rem;letter-spacing:.08em;color:#28C3B9;font-weight:700;margin-bottom:6px}
.msa-card ol{margin:8px 0 0;padding-left:20px}
.msa-card li{margin:4px 0;color:#B8C4D4;font-size:.9rem}
.msa-card li[data-active]{color:#F3F7FC;font-weight:600}
.msa-card .msa-btn{display:inline-block;background:#28C3B9;color:#002724;font-weight:600;
text-decoration:none;border:0;border-radius:10px;padding:10px 16px;cursor:pointer;font-size:.95rem}
.msa-card input{width:100%;box-sizing:border-box;background:#0A0E14;color:#E7ECF3;border:1px solid #2B3648;
border-radius:10px;padding:10px;font-family:monospace;font-size:.82rem;margin:8px 0}
.msa-card .msa-note{background:#18202D;border-radius:10px;padding:10px 12px;font-size:.88rem;color:#E7ECF3}
.msa-card .msa-meta{margin:10px 0 6px;font-size:.86rem;color:#DCE4F0;font-weight:600}
.msa-card ul.msa-attempts{margin:0 0 12px;padding-left:18px}
.msa-card ul.msa-attempts li{margin:5px 0;color:#DCE4F0;font-size:.85rem}
.msa-card pre{background:#0A0E14;color:#9AA8BC;border:1px solid #2B3648;border-radius:10px;padding:8px;
font-family:monospace;font-size:.78rem;overflow-x:auto;margin:6px 0}
.msa-card textarea{width:100%;min-height:130px;background:#0A0E14;color:#9AA8BC;border:1px solid #2B3648;
border-radius:10px;padding:8px;font-family:monospace;font-size:.78rem;box-sizing:border-box}
</style>"""


def _card(state: str, body: str) -> str:
    return (
        f'{_STYLE}<section class="msa-card" data-state="{html.escape(state)}" aria-live="polite">'
        f'<div class="msa-brand">MOTIONSALT AGENT</div>{body}</section>'
    )


def progress_card(step: int, elapsed: float = 0.0, note: str = "") -> str:
    rows = []
    for i, name in enumerate(STEPS):
        status = "Done" if i < step else f"Running ({elapsed:.1f}s)" if i == step else "Waiting"
        attr = ' data-active="true"' if i == step else ""
        rows.append(f"<li{attr}><span>{html.escape(name)}</span> <small>({html.escape(status)})</small></li>")
    note_html = f'<p class="msa-note">{html.escape(note)}</p>' if note else ""
    state = "connecting" if step == 3 else "starting"
    return _card(state, f"<h2>Starting MOTIONSALT Agent</h2><p>Keep this cell running while you chat in the app.</p>{note_html}<ol>{''.join(rows)}</ol>")


def connected_card(code: str, provider_label: str = "Cloudflare tunnel", notice: str = "") -> str:
    q = urllib.parse.quote(code, safe="")
    href = f"motionsalt-agent://connect?code={q}"
    esc_code = html.escape(code)
    notice_html = f'<p class="msa-note">{html.escape(notice)}</p>' if notice else ""
    return _card(
        "connected",
        f'<h2>Connected</h2>'
        f'{notice_html}'
        f'<p>Ready via {html.escape(provider_label)}. Return to the MOTIONSALT Agent app, or tap Continue below.</p>'
        f'<a class="msa-btn" href="{html.escape(href)}">Continue to App</a>'
        f'<input aria-label="Connection code" readonly value="{esc_code}" onclick="this.select()" />',
    )


def failure_card(
    headline: str,
    detail: str,
    diagnostics: str = "",
    attempts=(),
    probe_lines=(),
    redact=None,
) -> str:
    clean = redact or (lambda x: x)
    safe_headline = clean(headline)
    safe_detail = clean(detail)
    safe_diag = clean(diagnostics)
    tried_items = []
    for a in attempts or ():
        reason = ""
        if getattr(a, "detail", ""):
            non_empty = [ln.strip() for ln in str(a.detail).splitlines() if ln.strip()]
            if non_empty:
                reason = clean(non_empty[-1])[:180]
        kind_label = str(getattr(a, "kind", "unknown")).replace("_", " ")
        secs = float(getattr(a, "seconds", 0.0) or 0.0)
        label = clean(str(getattr(a, "label", getattr(a, "provider", "provider"))))
        suffix = f": {reason}" if reason else ""
        tried_items.append(
            f'<li><strong>{html.escape(label)}</strong> — {html.escape(kind_label)} ({secs:.1f}s){html.escape(suffix)}</li>'
        )
    tried_block = (
        f'<p class="msa-meta">Providers tried:</p><ul class="msa-attempts">{"".join(tried_items)}</ul>'
        if tried_items
        else ""
    )
    probe_clean = [clean(str(line)) for line in (probe_lines or ())]
    probe_block = (
        f'<p class="msa-meta">Network check:</p><pre>{html.escape(chr(10).join(probe_clean))}</pre>'
        if probe_clean
        else ""
    )
    diag_inner = probe_block + (
        _copy_box(safe_diag) if safe_diag else ""
    )
    diag = f'<details open><summary>Diagnostics</summary>{diag_inner}</details>' if diag_inner else ""
    return _card("failed", f"<h2>{html.escape(safe_headline)}</h2><p>{html.escape(safe_detail)}</p>{tried_block}{diag}")


def _copy_box(text: str, label: str = "Diagnostics") -> str:
    return (f'<div class="msa-diag">{COPY}<textarea readonly aria-label="{html.escape(label)}">{html.escape(text)}</textarea></div>')


def panel_card(text: str, title: str = "Backend status") -> str:
    """Live panel under the card: process state and backend log, readable and copyable without the app."""
    return _card("diagnostics", f"<h2>{html.escape(title)}</h2>{_copy_box(text, title)}")


def stopped_card(message: str = "Session stopped. Run the cell again to start a new session.") -> str:
    return _card("stopped", f"<h2>Session stopped</h2><p>{html.escape(message)}</p>")
