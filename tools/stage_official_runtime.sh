#!/bin/bash
# CL build: take the prepared runtime (Node.js, git and their libraries, npm, the SillyTavern bundle,
# tokenizers and license notices) out of an official Jiuguan release APK, instead of rebuilding it
# from Termux packages with tools/prepare.sh. Termux only keeps current package versions, so the
# pinned .debs in runtime/termux-packages.tsv disappear from its mirrors within weeks; the official
# APK carries exactly those binaries, already renamed and patched by prepare.sh.
#
# Only the app's own code (Kotlin, resources) is compiled from this repository. The SillyTavern
# bundle's corresponding-source link is pointed at this fork, as AGPL asks of a modified build.
#
# Usage: tools/stage_official_runtime.sh [release-tag]   (default: the tag in runtime/official-release.txt)
# Needs: curl, unzip, zip, python3
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
TAG="${1:-$(cat "$ROOT/runtime/official-release.txt")}"
UPSTREAM="https://github.com/Mtaisha/silly-tavern-apk"
FORK_URL="https://github.com/ilovetob4k3-dot/silly-tavern-apk"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/jiuguan-official.XXXXXX")"
trap 'rm -rf -- "$WORK"' EXIT

VER="${TAG#v}"
APK_URL="$UPSTREAM/releases/download/$TAG/jiuguan-$VER-st1.19.0-arm64.apk"
echo "== Download $APK_URL"
curl -sfL --retry 3 -o "$WORK/official.apk" "$APK_URL"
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
REV="$(python3 -I -c 'import json,sys;print(json.load(open(sys.argv[1]))["revision"])' <(unzip -p "$ASSETS/st-bundle.zip" .taverndroid-bundle.json))"
mkdir -p "$WORK/st/public/scripts/templates"
unzip -p "$ASSETS/st-bundle.zip" public/scripts/templates/welcomePanel.html \
    | sed -E "s#https://github.com/Mtaisha/[Ss]illy-[Tt]avern-apk#$FORK_URL#" > "$WORK/st/public/scripts/templates/welcomePanel.html"
grep -q "$FORK_URL" "$WORK/st/public/scripts/templates/welcomePanel.html" || { echo "source link not found in welcomePanel.html" >&2; exit 1; }
printf '{"version":"1.19.0","revision":"%scl1"}\n' "$REV" > "$WORK/st/.taverndroid-bundle.json"
(cd "$WORK/st" && zip -q -9 "$ASSETS/st-bundle.zip" public/scripts/templates/welcomePanel.html .taverndroid-bundle.json)
printf '%scl1\n' "$BASE" > "$ASSETS/st-bundle.version"
sed -i -E "s#^https://github.com/Mtaisha/[Ss]illy-[Tt]avern-apk\$#$FORK_URL (this build adds the Character Library browser bridge; upstream: $UPSTREAM)#" \
    "$ASSETS/THIRD_PARTY_NOTICES.txt"

du -sh "$JNI" "$ASSETS/st-bundle.zip"
echo "Staged the runtime of $TAG ($(cat "$ASSETS/st-bundle.version"))"
