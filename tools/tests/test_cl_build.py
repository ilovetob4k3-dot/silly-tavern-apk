"""The CL build path: what tools/stage_*.sh and .github/workflows/build-cl.yml ship.

The scripts are run for real, in a scratch copy of the repository, with stand-ins for curl and git
on PATH, so nothing is downloaded and the real checkout is never touched.
"""
from __future__ import annotations

import hashlib
import io
import json
import os
import re
import shutil
import stat
import subprocess
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
WORKFLOW = ROOT / ".github/workflows/build-cl.yml"
UPSTREAM = "https://github.com/Mtaisha/silly-tavern-apk"
FORK = "https://github.com/ilovetob4k3-dot/silly-tavern-apk"
HEX64 = re.compile(r"^[0-9a-f]{64}$")


def pins(path: Path) -> list[list[str]]:
    return [line.split() for line in path.read_text(encoding="utf-8").splitlines() if line.strip() and not line.startswith("#")]


def steps(workflow: str) -> list[str]:
    """The workflow's steps, as text blocks (no YAML parser needed)."""
    body = workflow.split("    steps:\n", 1)[1]
    return ["      - name:" + block for block in body.split("      - name:")[1:]]


def run_lines(step: str) -> str:
    """The shell script of a step: its run: line and everything indented below it."""
    match = re.search(r"^        run:(.*(?:\n(?:          .*|\s*))*)", step, re.MULTILINE)
    if not match:
        return ""
    # A block scalar (run: |) starts with its indicator; the script is the indented lines after it.
    return re.sub(r"^\s*[|>][-+]?\s*\n", "", match.group(1))


class ScratchRepo:
    """A copy of the files a staging script needs, plus a bin/ of stand-in programs."""

    def __init__(self, test: unittest.TestCase, *files: str):
        self.dir = Path(tempfile.mkdtemp(prefix="cl-build-test."))
        test.addCleanup(shutil.rmtree, self.dir)
        for rel in files:
            dest = self.dir / rel
            dest.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(ROOT / rel, dest)
        self.bin = self.dir / "fakebin"
        self.bin.mkdir()
        self.calls = self.dir / "calls.log"
        self.calls.touch()

    def fake(self, name: str, script: str) -> None:
        path = self.bin / name
        path.write_text("#!/bin/bash\n" + script)
        path.chmod(path.stat().st_mode | stat.S_IXUSR)

    def run(self, *args: str, **env: str) -> subprocess.CompletedProcess:
        full_env = {
            "PATH": f"{self.bin}:{os.environ['PATH']}",
            "HOME": str(self.dir),
            "TMPDIR": str(self.dir),
            "CALLS": str(self.calls),
            **env,
        }
        return subprocess.run(["bash", *args], cwd=self.dir, capture_output=True, text=True, env=full_env, timeout=120)


def fake_official_apk(st_version: str = "1.18.5") -> bytes:
    """A stand-in for an official Jiuguan APK, with the files tools/stage_official_runtime.sh takes."""
    bundle = io.BytesIO()
    with zipfile.ZipFile(bundle, "w") as z:
        z.writestr(".taverndroid-bundle.json", json.dumps({"version": st_version, "revision": "abc1234+p0a0b"}))
        z.writestr("public/scripts/templates/welcomePanel.html",
                   f'<a href="{UPSTREAM.replace("silly-tavern-apk", "Silly-Tavern-apk")}">Jiuguan source</a>\n')
        z.writestr("server.js", "// SillyTavern\n")
    notices = (
        "Jiuguan redistributes the pinned Termux packages listed below.\n"
        f"SillyTavern {st_version} (abc1234+p0a0b) and Jiuguan/TavernDroid - GNU AGPL-3.0\n"
        "Jiuguan modified SillyTavern on 2026-10-18; the exact changes are in patches/.\n"
        "All users, including people connecting through LAN access, can obtain the corresponding source at:\n"
        "https://github.com/Mtaisha/Silly-Tavern-apk\n"
        "Every signed Release publishes a jiuguan-*-corresponding-source.zip beside the APK.\n"
        "Upstream SillyTavern: https://github.com/SillyTavern/SillyTavern\n"
    )
    apk = io.BytesIO()
    with zipfile.ZipFile(apk, "w") as z:
        z.writestr("lib/arm64-v8a/libnode.so", b"\x7fELF node")
        z.writestr("assets/runtime/cert.pem", "certs")
        z.writestr("assets/runtime/openssl.cnf", "cnf")
        z.writestr("assets/npm.zip", b"npm")
        z.writestr("assets/npm.version", "10.9.0")
        z.writestr("assets/st-bundle.zip", bundle.getvalue())
        z.writestr("assets/st-bundle.version", f"{st_version}-abc1234+p0a0b")
        z.writestr("assets/THIRD_PARTY_NOTICES.txt", notices)
        z.writestr("assets/seed-cache/tokenizer.json", "{}")
        z.writestr("AndroidManifest.xml", b"manifest")
    return apk.getvalue()


# A curl stand-in: records the URL and writes $FAKE_DOWNLOAD (or junk) to the -o file.
FAKE_CURL = r'''
out=""; url=""
while [ $# -gt 0 ]; do
  case "$1" in -o) out="$2"; shift 2;; -*) shift;; *) url="$1"; shift;; esac
done
echo "curl $url" >> "$CALLS"
if [ -n "${FAKE_DOWNLOAD:-}" ]; then cp "$FAKE_DOWNLOAD" "$out"; else echo "not the release asset" > "$out"; fi
'''


class OfficialRuntimeTest(unittest.TestCase):
    """Finding 11: the native binaries taken from the official APK are checked against a pinned hash."""

    FILES = ("tools/stage_official_runtime.sh", "tools/fetch_official.sh", "runtime/official-release.txt",
             "runtime/android-preload.cjs")

    def test_the_pinned_release_names_its_assets_and_their_hashes(self):
        rows = pins(ROOT / "runtime/official-release.txt")
        self.assertTrue(rows, "runtime/official-release.txt has no release")
        for row in rows:
            self.assertEqual(len(row), 5, f"expected: tag apk apk-sha256 source-zip source-sha256, got {row}")
            tag, apk, apk_sha, source, source_sha = row
            self.assertRegex(tag, r"^v\d+(\.\d+)+$")
            self.assertTrue(apk.endswith("-arm64.apk"), apk)
            self.assertTrue(source.endswith("-corresponding-source.zip"), source)
            self.assertRegex(apk_sha, HEX64)
            self.assertRegex(source_sha, HEX64)
        self.assertEqual(rows[0][0], "v1.0.26102717")

    def scratch(self) -> ScratchRepo:
        repo = ScratchRepo(self, *[f for f in self.FILES if (ROOT / f).exists()])
        keep = repo.dir / "app/src/main/jniLibs/arm64-v8a/keep.so"
        keep.parent.mkdir(parents=True)
        keep.write_text("staged before")
        repo.fake("curl", FAKE_CURL)
        return repo

    def test_a_download_with_the_wrong_hash_is_refused_before_anything_is_unpacked(self):
        repo = self.scratch()
        repo.fake("unzip", 'echo "unzip $*" >> "$CALLS"; exit 1\n')
        result = repo.run("tools/stage_official_runtime.sh")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("SHA-256", result.stderr)
        self.assertNotIn("unzip", repo.calls.read_text(), "an unverified download was unpacked")
        self.assertTrue((repo.dir / "app/src/main/jniLibs/arm64-v8a/keep.so").exists())

    def test_a_release_that_is_not_pinned_is_refused_without_a_download(self):
        repo = self.scratch()
        result = repo.run("tools/stage_official_runtime.sh", "v9.9.9")
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("official-release.txt", result.stderr)
        self.assertNotIn("curl", repo.calls.read_text())

    def test_a_verified_release_is_staged_with_a_true_source_notice(self):
        repo = self.scratch()
        apk = repo.dir / "fake.apk"
        apk.write_bytes(fake_official_apk(st_version="1.18.5"))
        sha = hashlib.sha256(apk.read_bytes()).hexdigest()
        tag = "v1.0.99"
        (repo.dir / "runtime/official-release.txt").write_text(
            f"# test pin\n{tag} jiuguan-1.0.99-st1.18.5-arm64.apk {sha} "
            f"jiuguan-1.0.99-st1.18.5-corresponding-source.zip {'0' * 64}\n"
        )
        result = repo.run("tools/stage_official_runtime.sh", FAKE_DOWNLOAD=str(apk))
        self.assertEqual(result.returncode, 0, result.stderr + result.stdout)
        self.assertIn(f"curl {UPSTREAM}/releases/download/{tag}/jiuguan-1.0.99-st1.18.5-arm64.apk", repo.calls.read_text())

        assets = repo.dir / "app/src/main/assets"
        with zipfile.ZipFile(assets / "st-bundle.zip") as z:
            meta = json.loads(z.read(".taverndroid-bundle.json"))
            welcome = z.read("public/scripts/templates/welcomePanel.html").decode()
        # The bundle's version comes from the bundle, not from a hard-coded 1.19.0.
        self.assertEqual(meta["version"], "1.18.5")
        self.assertIn(FORK, welcome)
        self.assertEqual((assets / "st-bundle.version").read_text().strip(), "1.18.5-abc1234+p0a0bcl1")

        notices = (assets / "THIRD_PARTY_NOTICES.txt").read_text()
        self.assertNotIn("Every signed Release publishes", notices)
        self.assertIn(FORK, notices)
        self.assertIn(f"{UPSTREAM}/releases/download/{tag}/jiuguan-1.0.99-st1.18.5-corresponding-source.zip", notices)
        self.assertIn("SillyTavern 1.18.5 (abc1234+p0a0b) and Jiuguan/TavernDroid", notices)

    def test_the_runtime_source_zip_is_fetched_only_with_its_pinned_hash(self):
        repo = self.scratch()
        source = repo.dir / "source.zip"
        source.write_bytes(b"corresponding source")
        tag = "v1.0.99"
        good = hashlib.sha256(source.read_bytes()).hexdigest()
        pin = repo.dir / "runtime/official-release.txt"
        out = repo.dir / "out/runtime-source.zip"

        pin.write_text(f"{tag} a.apk {'0' * 64} jiuguan-1.0.99-corresponding-source.zip {'1' * 64}\n")
        bad = repo.run("tools/fetch_official.sh", "source", str(out), FAKE_DOWNLOAD=str(source))
        self.assertNotEqual(bad.returncode, 0)
        self.assertIn("SHA-256", bad.stderr)
        self.assertFalse(out.exists(), "a file with the wrong hash was left in place")

        pin.write_text(f"{tag} a.apk {'0' * 64} jiuguan-1.0.99-corresponding-source.zip {good}\n")
        ok = repo.run("tools/fetch_official.sh", "source", str(out), FAKE_DOWNLOAD=str(source))
        self.assertEqual(ok.returncode, 0, ok.stderr)
        self.assertEqual(out.read_bytes(), b"corresponding source")
        self.assertIn(f"curl {UPSTREAM}/releases/download/{tag}/jiuguan-1.0.99-corresponding-source.zip",
                      repo.calls.read_text())


class SillyTavernBundleTest(unittest.TestCase):
    """Finding 4 (and the re-review's Minor 5): GitHub builds ship the same SillyTavern as local
    builds, pinned by commit as well as tag, so a re-pointed upstream tag is refused."""

    PIN = (ROOT / "runtime/st-release.txt").read_text().split()

    # A git stand-in: "clone" makes the target directory, "rev-parse" answers $FAKE_REV.
    FAKE_GIT = r'''
echo "git $*" >> "$CALLS"
if [ "$1" = clone ]; then mkdir -p "${@: -1}"; exit 0; fi
if [ "$1" = -C ] && [ "$3" = rev-parse ]; then
  if [ "$4" = --short ]; then echo "${FAKE_REV:0:7}"; else echo "$FAKE_REV"; fi
  exit 0
fi
exit 1
'''

    def scratch(self) -> ScratchRepo:
        repo = ScratchRepo(self, "tools/stage_st_bundle.sh", "runtime/st-release.txt")
        notices = repo.dir / "app/src/main/assets/THIRD_PARTY_NOTICES.txt"
        notices.parent.mkdir(parents=True)
        notices.write_text("staged\n")
        repo.fake("git", self.FAKE_GIT)
        repo.fake("npm", 'echo "npm $*" >> "$CALLS"; exit 1\n')
        return repo

    def test_the_sillytavern_release_is_pinned_by_tag_and_commit(self):
        self.assertEqual(len(self.PIN), 2, self.PIN)
        self.assertRegex(self.PIN[0], r"^\d+\.\d+\.\d+$")
        self.assertRegex(self.PIN[1], r"^[0-9a-f]{40}$")
        self.assertEqual(self.PIN, ["1.20.1", "591f1ebe607ef8939317be695b4c6235b98ae4fc"])

    def test_stage_st_bundle_builds_the_pinned_release_by_default(self):
        repo = self.scratch()
        repo.run("tools/stage_st_bundle.sh", FAKE_REV=self.PIN[1])
        calls = repo.calls.read_text()
        self.assertIn(f"--branch {self.PIN[0]} https://github.com/SillyTavern/SillyTavern.git", calls)
        self.assertIn("npm ci", calls, "the pinned commit was not accepted")

    def test_a_clone_at_another_commit_is_refused_before_anything_is_installed(self):
        repo = self.scratch()
        result = repo.run("tools/stage_st_bundle.sh", FAKE_REV="0" * 40)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("commit", result.stderr)
        self.assertNotIn("npm", repo.calls.read_text())

    def test_an_unpinned_tag_needs_its_commit(self):
        repo = self.scratch()
        result = repo.run("tools/stage_st_bundle.sh", "1.99.0", FAKE_REV="1" * 40)
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("st-release.txt", result.stderr)
        self.assertNotIn("git clone", repo.calls.read_text())
        ok = repo.run("tools/stage_st_bundle.sh", "1.99.0", "1" * 40, FAKE_REV="1" * 40)
        self.assertIn("--branch 1.99.0 ", repo.calls.read_text())
        self.assertIn("npm ci", repo.calls.read_text(), ok.stderr)

    def test_the_release_notes_name_the_pinned_tag(self):
        publish = run_lines(next(s for s in steps(WORKFLOW.read_text()) if "gh release create" in run_lines(s)))
        line = next(l for l in publish.splitlines() if "ST_TAG" in l and "st-release.txt" in l)
        out = subprocess.run(["bash", "-c", line.strip() + '\necho "$ST_TAG"'], cwd=ROOT,
                             capture_output=True, text=True, timeout=30)
        self.assertEqual(out.stdout.strip(), self.PIN[0], out.stderr)

    def test_the_workflow_stages_the_pinned_sillytavern_before_building(self):
        names = [step.splitlines()[0] for step in steps(WORKFLOW.read_text())]
        scripts = [run_lines(step) for step in steps(WORKFLOW.read_text())]
        official = next(i for i, s in enumerate(scripts) if "tools/stage_official_runtime.sh" in s)
        bundle = next((i for i, s in enumerate(scripts) if "tools/stage_st_bundle.sh" in s), None)
        build = next(i for i, s in enumerate(scripts) if "assembleRelease" in s)
        self.assertIsNotNone(bundle, f"no step runs tools/stage_st_bundle.sh: {names}")
        self.assertTrue(official < bundle < build, names)
        # No tag on the command line: the script reads runtime/st-release.txt, as local builds do.
        self.assertRegex(scripts[bundle], r"bash tools/stage_st_bundle\.sh\s*$")


class WorkflowHygieneTest(unittest.TestCase):
    """Finding 10."""

    def setUp(self):
        self.text = WORKFLOW.read_text()
        self.steps = steps(self.text)

    def test_no_expression_is_pasted_into_a_shell_script(self):
        for step in self.steps:
            self.assertNotIn("${{", run_lines(step), step.splitlines()[0])

    def test_the_input_reaches_the_script_through_the_environment_quoted(self):
        step = next(s for s in self.steps if "tools/stage_official_runtime.sh" in run_lines(s))
        self.assertRegex(step, r"OFFICIAL_RELEASE: \$\{\{ (github\.event\.)?inputs\.official_release \}\}")
        self.assertIn('"$OFFICIAL_RELEASE"', run_lines(step))

    def test_the_token_is_not_kept_in_the_checkout_and_only_the_publish_step_gets_it(self):
        checkout = next(s for s in self.steps if "actions/checkout@" in s)
        self.assertRegex(checkout, r"with:\n\s+persist-credentials: false")
        holders = [s.splitlines()[0] for s in self.steps if "github.token" in s or "GITHUB_TOKEN" in s]
        self.assertEqual(holders, ["      - name: Publish release"])

    def test_two_builds_in_the_same_hour_get_different_release_tags(self):
        build = run_lines(next(s for s in self.steps if "assembleRelease" in run_lines(s)))
        self.assertIn("GITHUB_RUN_NUMBER", build)
        self.assertIn("GITHUB_RUN_ATTEMPT", build)
        publish = run_lines(next(s for s in self.steps if "gh release create" in run_lines(s)))
        self.assertIn('gh release create "v$VERSION_NAME"', publish)
        # Same hour, same VERSION_CODE, different runs: the names differ.
        names = set()
        for run_number in ("41", "42"):
            out = subprocess.run(
                ["bash", "-c", build.split("bash ./gradlew", 1)[0] + 'echo "$VERSION_NAME"'],
                capture_output=True, text=True, timeout=30,
                env={**os.environ, "GITHUB_RUN_NUMBER": run_number, "GITHUB_RUN_ATTEMPT": "1",
                     "GITHUB_ENV": os.devnull},
            )
            self.assertEqual(out.returncode, 0, out.stderr)
            names.add(out.stdout.strip())
        self.assertEqual(len(names), 2, names)


class SourceOfferTest(unittest.TestCase):
    """Finding 12: a CL APK says truly where its corresponding source is."""

    def test_the_workflow_attaches_the_runtime_source_beside_the_apk(self):
        text = WORKFLOW.read_text()
        fetch = next((run_lines(s) for s in steps(text) if "tools/fetch_official.sh source" in run_lines(s)), "")
        self.assertTrue(fetch, "no step fetches the official runtime's corresponding source")
        publish = run_lines(next(s for s in steps(text) if "gh release create" in run_lines(s)))
        self.assertIn("corresponding-source.zip", publish)

    def test_readme_describes_the_cl_build(self):
        text = (ROOT / "README.en.md").read_text(encoding="utf-8")
        for wanted in ("io.github.jiuguan.cl", ".github/workflows/build-cl.yml", "runtime/official-release.txt",
                       "corresponding-source.zip"):
            self.assertTrue(wanted in text, f"README.en.md does not mention {wanted}")
        for stale in ("This repository does not automatically build or sign APKs on GitHub",
                      "they do not build or sign APKs"):
            self.assertFalse(stale in text, f"README.en.md still says: {stale}")

    def test_readme_zh_describes_the_cl_build_and_the_login(self):
        text = (ROOT / "README.zh.md").read_text(encoding="utf-8")
        for wanted in ("io.github.jiuguan.cl", ".github/workflows/build-cl.yml", "runtime/official-release.txt",
                       "runtime/st-release.txt", "corresponding-source.zip",
                       # Opened from Chrome on the phone, SillyTavern now asks for the app's login.
                       "Chrome", "用户名和密码", "App 设置 → 系统 → 局域网和登录"):
            self.assertTrue(wanted in text, f"README.zh.md does not mention {wanted}")
        for stale in ("本仓库不会在 GitHub 上自动构建或签名 APK", "不构建或签名 APK", "GitHub 上只跑源码测试"):
            self.assertFalse(stale in text, f"README.zh.md still says: {stale}")

    def test_bilingual_readme_points_at_the_cl_build_and_the_login(self):
        text = (ROOT / "README.md").read_text(encoding="utf-8")
        for wanted in ("io.github.jiuguan.cl", ".github/workflows/build-cl.yml", "corresponding-source.zip",
                       "用户名和密码", "user name and password", "App 设置 → 系统 → 局域网和登录"):
            self.assertTrue(wanted in text, f"README.md does not mention {wanted}")


if __name__ == "__main__":
    unittest.main()
