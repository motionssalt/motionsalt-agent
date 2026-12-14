import json
import re
import unittest
from pathlib import Path


REPO_ROOT = Path(__file__).resolve().parents[2]
NOTEBOOK_PATH = REPO_ROOT / "notebooks" / "MotionSalt_Agent_App.ipynb"


class NotebookValidityTest(unittest.TestCase):
    def test_colab_notebook_is_valid_and_has_launch_cell(self):
        self.assertTrue(NOTEBOOK_PATH.is_file(), f"Missing notebook: {NOTEBOOK_PATH}")
        raw = NOTEBOOK_PATH.read_text(encoding="utf-8")
        nb = json.loads(raw)

        self.assertEqual(nb.get("nbformat"), 4)
        minor = nb.get("nbformat_minor")
        self.assertIsInstance(minor, int)
        self.assertGreaterEqual(minor, 0)

        meta = nb.get("metadata") or {}
        self.assertIsInstance(meta, dict)
        self.assertIn("kernelspec", meta)

        cells = nb.get("cells")
        self.assertIsInstance(cells, list)
        self.assertGreater(len(cells), 0, "Notebook must contain at least one cell")

        code_cells = [c for c in cells if isinstance(c, dict) and c.get("cell_type") == "code"]
        self.assertGreater(len(code_cells), 0, "Notebook must contain at least one code cell")

        for c in cells:
            if minor >= 5:
                cid = c.get("id")
                self.assertIsInstance(cid, str)
                self.assertRegex(cid, r"^[A-Za-z0-9_-]{1,64}$")

        launch = code_cells[0]
        self.assertEqual((launch.get("metadata") or {}).get("cellView"), "form")
        src = "".join(launch.get("source") or [])
        self.assertIn("#@title", src)
        self.assertIn("motionssalt/motionsalt-agent", src)
        self.assertIn("from agyhost.colab import run", src)
        self.assertIn("start_motionsalt_agent()", src)


if __name__ == "__main__":
    unittest.main()
