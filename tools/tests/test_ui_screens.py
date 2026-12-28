"""Runs ui_screens.test.mjs against the extra screens' modules, and checks that the app serves all of them."""
import pathlib
import re
import shutil
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[2]
UI = ROOT / "app/src/main/assets/ui"


class UiScreensTest(unittest.TestCase):
    @unittest.skipUnless(shutil.which("node"), "needs node")
    def test_modules(self):
        with tempfile.TemporaryDirectory() as folder:
            for module in UI.glob("*.js"):
                shutil.copy(module, folder)
            shutil.copy(pathlib.Path(__file__).with_name("ui_screens.test.mjs"), folder)
            (pathlib.Path(folder) / "package.json").write_text('{"type":"module"}')
            run = subprocess.run(["node", "--test", "ui_screens.test.mjs"], cwd=folder, capture_output=True, text=True)
            self.assertEqual(run.returncode, 0, run.stdout + run.stderr)

    def test_every_import_exists_under_a_name_the_app_serves(self):
        for module in UI.glob("*.js"):
            self.assertRegex(module.name, r"^[a-z]+(\.[a-z]+)+$")  # ScreenFiles.kt
            if module.name == "editor.bundle.js":
                continue
            for name in re.findall(r"""(?:from|import)\s*\(?\s*'\./([^']+)'""", module.read_text(encoding="utf-8")):
                self.assertTrue((UI / name).is_file(), f"{module.name} imports {name}")


if __name__ == "__main__":
    unittest.main()
