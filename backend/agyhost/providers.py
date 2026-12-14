"""Allowed API-key providers for FreeLLMAPI (B2/B3).

Only providers authenticated via explicit user API keys are included.
Keyless/anonymous providers and providers that borrow subscription or app logins
(such as puter) are strictly excluded.
"""
from __future__ import annotations

from dataclasses import dataclass
from typing import Optional
import requests


@dataclass(frozen=True)
class ApiProviderSpec:
    id: str
    name: str
    key_url: str
    test_url: str
    auth_header: str = "Authorization"
    auth_prefix: str = "Bearer "


PROVIDERS: tuple[ApiProviderSpec, ...] = (
    ApiProviderSpec("google", "Google AI Studio", "https://aistudio.google.com/apikey",
                    "https://generativelanguage.googleapis.com/v1beta/models", "x-goog-api-key", ""),
    ApiProviderSpec("groq", "Groq", "https://console.groq.com/keys",
                    "https://api.groq.com/openai/v1/models"),
    ApiProviderSpec("openrouter", "OpenRouter", "https://openrouter.ai/keys",
                    "https://openrouter.ai/api/v1/auth/key"),
    ApiProviderSpec("cerebras", "Cerebras", "https://cloud.cerebras.ai",
                    "https://api.cerebras.ai/v1/models"),
    ApiProviderSpec("mistral", "Mistral", "https://console.mistral.ai/api-keys/",
                    "https://api.mistral.ai/v1/models"),
    ApiProviderSpec("nvidia", "NVIDIA NIM", "https://build.nvidia.com/settings/api-keys",
                    "https://integrate.api.nvidia.com/v1/models"),
    ApiProviderSpec("cohere", "Cohere", "https://dashboard.cohere.com/api-keys",
                    "https://api.cohere.com/v1/models"),
    ApiProviderSpec("huggingface", "HuggingFace Router", "https://huggingface.co/settings/tokens",
                    "https://huggingface.co/api/whoami-v2"),
    ApiProviderSpec("ollama", "Ollama Cloud", "https://ollama.com/settings/keys",
                    "https://ollama.com/v1/models"),
    ApiProviderSpec("zhipu", "Zhipu AI (Z.ai)", "https://z.ai/manage-apikey/apikey-list",
                    "https://api.z.ai/api/paas/v4/models"),
    ApiProviderSpec("requesty", "Requesty", "https://www.requesty.ai",
                    "https://router.requesty.ai/v1/models"),
    ApiProviderSpec("routeway", "Routeway", "https://routeway.ai",
                    "https://api.routeway.ai/v1/models"),
    ApiProviderSpec("sealion", "SEA-LION", "https://sea-lion.ai",
                    "https://api.sea-lion.ai/v1/models"),
    ApiProviderSpec("longcat", "LongCat", "https://longcat.chat/platform",
                    "https://api.longcat.chat/openai/v1/models"),
    ApiProviderSpec("cloudflare", "Cloudflare Workers AI", "https://dash.cloudflare.com",
                    "https://api.cloudflare.com/client/v4/user/tokens/verify"),
)

BY_ID: dict[str, ApiProviderSpec] = {p.id: p for p in PROVIDERS}
ALLOWED_IDS: frozenset[str] = frozenset(BY_ID.keys())


def test_provider_key(provider_id: str, raw_key: str, *, override_url: Optional[str] = None,
                      timeout: float = 12.0) -> tuple[bool, str]:
    spec = BY_ID.get(provider_id)
    if spec is None:
        return False, f"Unsupported provider: {provider_id}"
    trimmed = (raw_key or "").strip()
    if not trimmed:
        return False, "Enter an API key first."
    token = trimmed
    if spec.id == "cloudflare":
        parts = trimmed.split(":", 1)
        if len(parts) != 2 or not parts[0].strip() or not parts[1].strip():
            return False, "Cloudflare key must be formatted as account_id:api_token."
        token = parts[1].strip()
    url = override_url or spec.test_url
    try:
        resp = requests.get(
            url,
            headers={
                spec.auth_header: f"{spec.auth_prefix}{token}",
                "Accept": "application/json",
                "User-Agent": "MOTIONSALT-Agent/1.0",
            },
            timeout=timeout,
        )
        if 200 <= resp.status_code < 300:
            return True, f"{spec.name}: key accepted (HTTP {resp.status_code})."
        if resp.status_code in (401, 403):
            return False, f"{spec.name}: key rejected (HTTP {resp.status_code})."
        if resp.status_code == 429:
            return True, f"{spec.name}: key recognized, currently rate-limited (HTTP 429)."
        return False, f"{spec.name}: returned HTTP {resp.status_code}."
    except requests.RequestException as exc:
        return False, f"Network error testing {spec.name}: {type(exc).__name__}"
