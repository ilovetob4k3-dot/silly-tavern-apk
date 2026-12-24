"""taverndroid.js: what the Back button does on each kind of page.

The app reads window.__taverndroidBack()'s answer:
  true       SillyTavern has a panel open: send Escape
  'handled'  Character Library closed its top layer itself: do nothing more
  'history'  older Character Library: one history step closes its top layer
  'leave'    Character Library with nothing open: go back to SillyTavern
  false      anything else: send the app to the background
"""
import json
import shutil
import subprocess
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / "app/src/main/assets/taverndroid.js"
HARNESS = Path(__file__).with_name("taverndroid_back_harness.cjs")
NODE = shutil.which("node")


@unittest.skipUnless(NODE, "node is not installed")
class TavernDroidBackTest(unittest.TestCase):
    def back(self, **page):
        result = subprocess.run(
            [NODE, str(HARNESS), str(SCRIPT), json.dumps(page)],
            capture_output=True, text=True, timeout=30,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return json.loads(result.stdout)

    # ---- Character Library 7.4+: it closes its own top layer

    def test_cl_closes_its_top_layer_itself(self):
        out = self.back(clCloseTopLayer=True, clHasOpenLayer=False)
        self.assertEqual(out["answer"], "handled")
        # The newer hook decides alone; the older partial list is not consulted.
        self.assertEqual(out["calls"], ["clCloseTopLayer"])

    def test_cl_with_nothing_open_leaves_for_sillytavern(self):
        out = self.back(clCloseTopLayer=False, clHasOpenLayer=True)
        self.assertEqual(out["answer"], "leave")
        self.assertEqual(out["calls"], ["clCloseTopLayer"])

    def test_cl_hook_that_throws_keeps_the_page(self):
        # CL's contract: a throw means stay on the page and do nothing more (never leave by accident).
        self.assertEqual(self.back(clCloseTopLayer="throw")["answer"], "handled")
        self.assertEqual(self.back(clCloseTopLayer="throw", clHasOpenLayer=False)["answer"], "handled")

    # ---- older Character Library: keeps the clHasOpenLayer / history behaviour

    def test_older_cl_with_a_layer_open_takes_a_history_step(self):
        self.assertEqual(self.back(clHasOpenLayer=True)["answer"], "history")

    def test_older_cl_with_nothing_open_leaves(self):
        self.assertEqual(self.back(clHasOpenLayer=False)["answer"], "leave")

    # ---- other pages

    def test_sillytavern_page_with_nothing_open_goes_to_the_background(self):
        self.assertIs(self.back(ids=["sheld"])["answer"], False)

    def test_sillytavern_page_with_a_dialog_open_sends_escape(self):
        self.assertIs(self.back(ids=["sheld"], dialogOpen=True)["answer"], True)

    def test_sillytavern_page_ignores_cl_hooks_in_its_own_window(self):
        out = self.back(ids=["sheld"], clCloseTopLayer=True)
        self.assertIs(out["answer"], False)
        self.assertEqual(out["calls"], [])

    # ---- Character Library's embedded panel on the SillyTavern page (CL 7.5+)

    def test_embedded_panel_open_closes_its_top_layer_or_itself(self):
        out = self.back(ids=["sheld"], clEmbeddedBack=True)
        self.assertEqual(out["answer"], "handled")
        self.assertEqual(out["calls"], ["clEmbeddedBack"])

    def test_embedded_panel_not_shown_leaves_sillytavern_as_before(self):
        self.assertIs(self.back(ids=["sheld"], clEmbeddedBack=False)["answer"], False)
        self.assertIs(self.back(ids=["sheld"], clEmbeddedBack=False, dialogOpen=True)["answer"], True)

    def test_embedded_panel_hook_that_throws_falls_back_to_sillytavern(self):
        self.assertIs(self.back(ids=["sheld"], clEmbeddedBack="throw")["answer"], False)

    def test_a_page_with_no_cl_hooks_such_as_login_goes_to_the_background(self):
        # ST's /login has no #sheld and no CL hooks: Back minimises, as before the CL change.
        self.assertIs(self.back(path="login")["answer"], False)


if __name__ == "__main__":
    unittest.main()
