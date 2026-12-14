"""GitHub Release asset store with safe replacement.

Replacement protocol (an asset is never deleted before its successor is complete):
  1. upload  NAME.new      (GitHub only marks an asset state=uploaded when complete)
  2. rename  NAME  -> NAME.prev
  3. rename  NAME.new -> NAME
  4. delete  NAME.prev
Read order is NAME.new, NAME, NAME.prev, so a crash at any step still yields one complete copy.
The token is only ever sent to the GitHub API host given in `api` and is never put in messages.
"""
import re
import time

import requests

MAX_ASSET_BYTES = 2 * 1024 ** 3 - 64 * 1024 ** 2   # below GitHub's 2 GiB limit
MAX_ASSETS_PER_RELEASE = 1000


class GitHubError(Exception):
    def __init__(self, msg, status=None):
        super().__init__(msg)
        self.status = status


class TooLarge(GitHubError):
    pass


class PublicRepoRefused(GitHubError):
    pass


class DeletionRefused(GitHubError):
    """Releases hold every teammate's saved state: the app never deletes one unless a person asked for it."""


def _redact(text, token):
    return str(text).replace(token, "<token>") if token else str(text)


class ReleaseStore:
    def __init__(self, repo, token, api="https://api.github.com", session=None, retries=3, sleep=time.sleep):
        self.repo, self.token, self.api = repo, token, api.rstrip("/")
        self.http = session or requests.Session()
        self.retries, self.sleep = retries, sleep

    # ---- low level -------------------------------------------------------------------------
    def _headers(self, extra=None):
        h = {"Authorization": "Bearer " + self.token, "Accept": "application/vnd.github+json",
             "X-GitHub-Api-Version": "2022-11-28", "User-Agent": "motionsalt-agent"}
        h.update(extra or {})
        return h

    def _req(self, method, url, ok=(200, 201, 204), headers=None, **kw):
        if not url.startswith("http"):
            url = self.api + url
        last = None
        for attempt in range(self.retries):
            try:
                r = self.http.request(method, url, headers=self._headers(headers), timeout=120, **kw)
            except requests.RequestException as e:
                last = GitHubError("network error: " + _redact(e, self.token))
                self.sleep(1.5 * (attempt + 1))
                continue
            if r.status_code in ok:
                return r
            if r.status_code in (429, 502, 503, 504) or (r.status_code == 403 and "rate limit" in r.text.lower()):
                last = GitHubError(f"GitHub busy ({r.status_code})", r.status_code)
                self.sleep(2.0 * (attempt + 1))
                continue
            raise GitHubError(f"GitHub {method} {url.split('?')[0].replace(self.api, '')} -> {r.status_code}: "
                              + _redact(r.text[:200], self.token), r.status_code)
        raise last or GitHubError("request failed")

    # ---- repo guard ------------------------------------------------------------------------
    def require_private(self):
        r = self._req("GET", f"/repos/{self.repo}")
        if not r.json().get("private"):
            raise PublicRepoRefused(f"{self.repo} is public. User data is only written to private repositories.")
        return True

    # ---- releases --------------------------------------------------------------------------
    def get_release(self, tag):
        try:
            return self._req("GET", f"/repos/{self.repo}/releases/tags/{tag}").json()
        except GitHubError as e:
            if e.status == 404:
                return None
            raise

    def ensure_release(self, tag, body=""):
        rel = self.get_release(tag)
        if rel:
            return rel
        try:
            return self._req("POST", f"/repos/{self.repo}/releases",
                             json={"tag_name": tag, "name": tag, "body": body, "draft": False,
                                   "prerelease": True}).json()
        except GitHubError as e:
            if e.status == 422:          # lost a creation race
                rel = self.get_release(tag)
                if rel:
                    return rel
            raise

    def list_releases(self, prefix=""):
        out, page = [], 1
        while True:
            items = self._req("GET", f"/repos/{self.repo}/releases?per_page=100&page={page}").json()
            out += [r for r in items if r.get("tag_name", "").startswith(prefix)]
            if len(items) < 100:
                return out
            page += 1

    allow_release_delete = False     # B5: only an explicit, person-initiated purge flips this

    def delete_release(self, rel):
        if not self.allow_release_delete:
            raise DeletionRefused("Deleting data repo releases is disabled for the running agent.")
        self._req("DELETE", f"/repos/{self.repo}/releases/{rel['id']}", ok=(204,))
        try:
            self._req("DELETE", f"/repos/{self.repo}/git/refs/tags/{rel['tag_name']}", ok=(204, 422, 404))
        except GitHubError:
            pass

    # ---- assets ----------------------------------------------------------------------------
    def list_assets(self, rel):
        out, page = [], 1
        while True:
            items = self._req("GET", f"/repos/{self.repo}/releases/{rel['id']}/assets?per_page=100&page={page}").json()
            out += items
            if len(items) < 100:
                return out
            page += 1

    def upload(self, rel, name, data):
        """`data` is bytes or an open binary file."""
        base = rel["upload_url"].split("{")[0]
        r = self._req("POST", base, ok=(201,), params={"name": name},
                      headers={"Content-Type": "application/octet-stream"}, data=data)
        return r.json()

    def rename_asset(self, asset, new_name):
        return self._req("PATCH", f"/repos/{self.repo}/releases/assets/{asset['id']}", json={"name": new_name}).json()

    def delete_asset(self, asset):
        self._req("DELETE", f"/repos/{self.repo}/releases/assets/{asset['id']}", ok=(204, 404))

    def download(self, asset):
        r = self._req("GET", f"/repos/{self.repo}/releases/assets/{asset['id']}",
                      headers={"Accept": "application/octet-stream"}, allow_redirects=True)
        return r.content

    # ---- safe replace / robust read ---------------------------------------------------------
    @staticmethod
    def _by_name(assets):
        return {a["name"]: a for a in assets if a.get("state", "uploaded") == "uploaded"}

    def normalize(self, rel, name):
        """Repair leftovers of an interrupted replace; returns the asset map afterwards."""
        by = self._by_name(self.list_assets(rel))
        cur, new, prev = by.get(name), by.get(name + ".new"), by.get(name + ".prev")
        if cur is None and new is not None:
            self.rename_asset(new, name)
            new = None
        elif cur is None and prev is not None:
            self.rename_asset(prev, name)
            prev = None
        if new is not None and cur is not None:
            self.delete_asset(new)
        if prev is not None and (cur is not None or by.get(name + ".new") is None):
            if cur is not None:
                self.delete_asset(prev)
        # drop incomplete uploads of ours
        for a in self.list_assets(rel):
            if a["name"] in (name, name + ".new", name + ".prev") and a.get("state", "uploaded") != "uploaded":
                self.delete_asset(a)
        return self._by_name(self.list_assets(rel))

    def put(self, rel, name, data, size=None):
        if size is not None and size > MAX_ASSET_BYTES:
            raise TooLarge(f"{name} is {size} bytes; the limit is {MAX_ASSET_BYTES}")
        if isinstance(data, (bytes, bytearray)) and len(data) > MAX_ASSET_BYTES:
            raise TooLarge(f"{name} is too large")
        by = self.normalize(rel, name)
        existing = by.get(name)
        new = self.upload(rel, name + ".new", data)
        if new.get("state", "uploaded") != "uploaded":
            self.delete_asset(new)
            raise GitHubError("upload did not complete")
        if existing is not None:
            self.rename_asset(existing, name + ".prev")
        self.rename_asset(new, name)
        if existing is not None:
            by2 = self._by_name(self.list_assets(rel))
            if name + ".prev" in by2:
                self.delete_asset(by2[name + ".prev"])
        return True

    def get(self, rel, name):
        """Best complete copy of `name`, or None."""
        by = self._by_name(self.list_assets(rel))
        for cand in (name + ".new", name, name + ".prev"):
            if cand in by:
                return self.download(by[cand])
        return None

    def names(self, rel):
        out = set()
        for n in self._by_name(self.list_assets(rel)):
            out.add(re.sub(r"\.(new|prev)$", "", n))
        return out

    def remove(self, rel, name):
        for a in self.list_assets(rel):
            if a["name"] in (name, name + ".new", name + ".prev"):
                self.delete_asset(a)
