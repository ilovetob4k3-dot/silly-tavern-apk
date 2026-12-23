#!/bin/bash
# CL build: take the prepared runtime (Node.js, git and their libraries, npm, the SillyTavern bundle,
# tokenizers and license notices) out of an official Jiuguan release APK, instead of rebuilding it
# from Termux packages with tools/prepare.sh. Termux only keeps current package versions, so the
# pinned .debs in runtime/termux-packages.tsv disappear from its mirrors within weeks; the official
# APK carries exactly those binaries, already renamed and patched by prepare.sh.
#
# The APK must be one pinned in runtime/official-release.txt, and its SHA-256 must match the pin
# (tools/fetch_official.sh checks it before anything is unpacked).
#
# Only the app's own code (Kotlin, resources) is compiled from this repository. The SillyTavern
# bundle's corresponding-source link is pointed at this fork, as AGPL asks of a modified build, and
# the license notices say where the runtime binaries' corresponding source is.
#
# Usage: tools/stage_official_runtime.sh [release-tag]   (default: the first release in runtime/official-release.txt)
# Needs: curl, sha256sum, unzip, zip, python3
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
UPSTREAM="https://github.com/Mtaisha/silly-tavern-apk"
FORK_URL="https://github.com/ilovetob4k3-dot/silly-tavern-apk"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/jiuguan-official.XXXXXX")"
trap 'rm -rf -- "$WORK"' EXIT

PIN="$(bash "$ROOT/tools/fetch_official.sh" pin "${1:-}")"
read -r TAG APK_ASSET _ SOURCE_ASSET _ <<< "$PIN"
bash "$ROOT/tools/fetch_official.sh" apk "$WORK/official.apk" "$TAG"
unzip -q "$WORK/official.apk" 'lib/arm64-v8a/*' 'assets/*' -d "$WORK/x"

JNI="$ROOT/app/src/main/jniLibs/arm64-v8a"
ASSETS="$ROOT/app/src/main/assets"
rm -rf "$JNI" "$ASSETS/runtime" "$ASSETS/seed-cache"
mkdir -p "$JNI" "$ASSETS/runtime" "$ASSETS/seed-cache"
cp "$WORK/x/lib/arm64-v8a/"*.so "$JNI/"
cp "$WORK/x/assets/runtime/cert.pem" "$WORK/x/assets/runtime/openssl.cnf" "$ASSETS/runtime/"
cp "$ROOT/runtime/android-preload.cjs" "$ASSETS/runtime/"
cp "$WORK/x/assets/npm.zip" "$WORK/x/assets/npm.version" "$WORK/x/assets/st-bundle.zip" \
   "$WORK/x/assets/THIRD_PARTY_NOTICES.txt" "$ASSETS/"
cp "$WORK/x/assets/seed-cache/"* "$ASSETS/seed-cache/"

echo "== Point the SillyTavern bundle's source link at this fork"
BASE="$(cat "$WORK/x/assets/st-bundle.version")"
read -r ST_VER REV < <(unzip -p "$ASSETS/st-bundle.zip" .taverndroid-bundle.json \
    | python3 -I -c 'import json,sys;d=json.load(sys.stdin);print(d["version"], d["revision"])')
[ -n "${REV:-}" ] || { echo "No version in the bundle's .taverndroid-bundle.json" >&2; exit 1; }
mkdir -p "$WORK/st/public/scripts/templates"
unzip -p "$ASSETS/st-bundle.zip" public/scripts/templates/welcomePanel.html \
    | sed -E "s#https://github.com/Mtaisha/[Ss]illy-[Tt]avern-apk#$FORK_URL#" > "$WORK/st/public/scripts/templates/welcomePanel.html"
grep -q "$FORK_URL" "$WORK/st/public/scripts/templates/welcomePanel.html" || { echo "source link not found in welcomePanel.html" >&2; exit 1; }
printf '{"version":"%s","revision":"%scl1"}\n' "$ST_VER" "$REV" > "$WORK/st/.taverndroid-bundle.json"
(cd "$WORK/st" && zip -q -9 "$ASSETS/st-bundle.zip" public/scripts/templates/welcomePanel.html .taverndroid-bundle.json)
printf '%scl1\n' "$BASE" > "$ASSETS/st-bundle.version"

echo "== Say in the license notices where this build's corresponding source is"
python3 -I - "$ASSETS/THIRD_PARTY_NOTICES.txt" "$FORK_URL" "$UPSTREAM" "$TAG" "$SOURCE_ASSET" <<'PY'
import re
import sys

path, fork, upstream, tag, source = sys.argv[1:]
text = open(path, encoding="utf-8").read()
url_line = re.compile(r"^https://github\.com/Mtaisha/[Ss]illy-[Tt]avern-apk$", re.MULTILINE)
offer = "Every signed Release publishes a jiuguan-*-corresponding-source.zip beside the APK.\n"
if len(url_line.findall(text)) != 1 or text.count(offer) != 1:
    sys.exit("THIRD_PARTY_NOTICES.txt: the source-offer lines were not found exactly once")
text = url_line.sub(f"{fork} (this build adds the Character Library browser bridge; upstream: {upstream})", text)
text = text.replace(offer, (
    f"This build's app code and SillyTavern patches are in that repository at the commit it was built from.\n"
    f"Its Node.js, git, npm and Termux library binaries are those of the official Jiuguan release {tag};\n"
    f"their corresponding source is {upstream}/releases/download/{tag}/{source}\n"
    f"(CL builds published by that repository's GitHub Actions attach a copy beside the APK).\n"
))
open(path, "w", encoding="utf-8").write(text)
PY

du -sh "$JNI" "$ASSETS/st-bundle.zip"
echo "Staged the runtime of $TAG ($(cat "$ASSETS/st-bundle.version"))"
