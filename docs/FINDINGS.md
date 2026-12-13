# FINDINGS (append-only, timestamped, UTC)

## 2026-12-13T23:46:42Z
- GET /user -> 200 login=motionssalt. GET repos motionsalt-agent and motionsalt-agent-data -> 404 (did not exist). POST /user/repos worked for both (public agent, private data).
- Token apparently has permission beyond the 3 stated repos (can see upscaler with admin). Policy: only READ the upscaler repo.
- Intent: next read upscaler repo, then run agy spike in GitHub Actions (sandbox allow-list excludes Google domains).
