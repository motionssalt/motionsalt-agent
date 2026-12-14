import sys
from pathlib import Path
import pytest
sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from agyhost.github_store import ReleaseStore, DeletionRefused


class Boom:
    def request(self, *a, **k):
        raise AssertionError("no HTTP call may be made when deletion is refused")


def test_release_deletion_refused_without_http_call():
    rs = ReleaseStore("o/r", "tok", session=Boom())
    with pytest.raises(DeletionRefused):
        rs.delete_release({"id": 1, "tag_name": "a.x.auth"})


def test_no_server_route_deletes_releases():
    src = (Path(__file__).resolve().parents[1] / "agyhost" / "server.py").read_text()
    assert "purge_account" not in src and "delete_release" not in src
