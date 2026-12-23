"""runtime/android-preload.cjs: git child processes keep the app's git paths.

simple-git 4 (SillyTavern 1.20+) strips every GIT_* variable from the env it
hands to git. The app's git is a Termux build that needs the ones the app sets
(exec path, templates, CA bundle, no system config), so the preload puts the
values the app started Node with back for git commands only.
"""
import os
import shutil
import stat
import subprocess
import tempfile
import textwrap
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
PRELOAD = ROOT / "runtime" / "android-preload.cjs"
NODE = shutil.which("node")

EXEC_PATH = "/opt/jg/git-core"
TEMPLATE_DIR = "/opt/jg/git-templates"
CAINFO = "/opt/jg/cert.pem"
# What the stand-in programs print: every GIT_* variable the app sets.
APP_GIT_ENV = f"{EXEC_PATH}|{TEMPLATE_DIR}|{CAINFO}|1"


@unittest.skipUnless(NODE, "node is not installed")
class AndroidPreloadGitEnvTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        self.bin = self.tmp / "bin"
        self.bin.mkdir()
        # A stand-in for git, and for any other program, that prints the two variables.
        for name in ("git", "tool"):
            script = self.bin / name
            script.write_text('#!/bin/sh\nprintf "%s|%s|%s|%s" "$GIT_EXEC_PATH" "$GIT_TEMPLATE_DIR" "$GIT_SSL_CAINFO" "$GIT_CONFIG_NOSYSTEM"\n')
            script.chmod(script.stat().st_mode | stat.S_IXUSR)

    def run_node(self, source, suffix):
        script = self.tmp / f"case{suffix}"
        script.write_text(textwrap.dedent(source))
        env = {
            "PATH": f"{self.bin}:{os.environ.get('PATH', '')}",
            "GIT_EXEC_PATH": EXEC_PATH,
            "GIT_TEMPLATE_DIR": TEMPLATE_DIR,
            "GIT_SSL_CAINFO": CAINFO,
            "GIT_CONFIG_NOSYSTEM": "1",
            "TAVERNDROID_SHELL": "/bin/sh",
            "BIN": str(self.bin),
        }
        result = subprocess.run(
            [NODE, "--require", str(PRELOAD), str(script)],
            capture_output=True, text=True, env=env, timeout=30,
        )
        self.assertEqual(result.returncode, 0, result.stderr)
        return result.stdout

    def test_esm_spawn_of_git_with_stripped_env_gets_paths_back(self):
        # simple-git's shape: a named ESM import of spawn, and an env without the two variables.
        out = self.run_node("""
            import { spawn } from 'node:child_process';
            const p = spawn('git', ['--version'], { env: { PATH: process.env.BIN } });
            p.stdout.pipe(process.stdout);
        """, ".mjs")
        self.assertEqual(out, APP_GIT_ENV)

    def test_spawn_sync_of_git_by_full_path_gets_paths_back(self):
        out = self.run_node("""
            const { spawnSync } = require('node:child_process');
            const r = spawnSync(process.env.BIN + '/git', [], { env: {}, encoding: 'utf8' });
            process.stdout.write(r.stdout);
        """, ".cjs")
        self.assertEqual(out, APP_GIT_ENV)

    def test_values_the_caller_sets_are_kept(self):
        out = self.run_node("""
            const { spawnSync } = require('node:child_process');
            const env = { GIT_EXEC_PATH: '/caller/core', GIT_TEMPLATE_DIR: '/caller/tpl' };
            process.stdout.write(spawnSync(process.env.BIN + '/git', [], { env, encoding: 'utf8' }).stdout);
        """, ".cjs")
        self.assertEqual(out, f"/caller/core|/caller/tpl|{CAINFO}|1")

    def test_other_programs_do_not_get_the_paths(self):
        out = self.run_node("""
            const { spawnSync } = require('node:child_process');
            process.stdout.write(spawnSync(process.env.BIN + '/tool', [], { env: {}, encoding: 'utf8' }).stdout);
        """, ".cjs")
        self.assertEqual(out, "|||")


if __name__ == "__main__":
    unittest.main()
