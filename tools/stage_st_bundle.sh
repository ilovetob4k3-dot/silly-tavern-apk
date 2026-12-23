#!/bin/bash
# CL build: replace the staged SillyTavern bundle (app/src/main/assets/st-bundle.zip) with a given
# SillyTavern release, built the same way tools/prepare.sh builds it: the tagged source, the
# patches in patches/, and production node_modules. Run after tools/stage_official_runtime.sh,
# which supplies Node.js, git and npm; only the SillyTavern bundle changes here.
#
# SillyTavern has no native Node modules (onnxruntime ships as WebAssembly), so node_modules
# installed on this machine run unchanged on the phone.
#
# Local builds and .github/workflows/build-cl.yml both build the release pinned in
# runtime/st-release.txt (tag and commit), so an APK from either path carries the same SillyTavern,
# and a tag re-pointed upstream is refused instead of shipped.
#
# Usage: tools/stage_st_bundle.sh [sillytavern-tag [commit]]   (default: runtime/st-release.txt)
# Needs: git, node + npm, patch, zip, python3
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
read -r PIN_TAG PIN_COMMIT _ < "$ROOT/runtime/st-release.txt" || true
TAG="${1:-${PIN_TAG:-}}"
if [ -n "${2:-}" ]; then
    COMMIT="$2"
elif [ -n "$TAG" ] && [ "$TAG" = "${PIN_TAG:-}" ]; then
    COMMIT="${PIN_COMMIT:-}"
else
    echo "SillyTavern '$TAG' is not pinned in runtime/st-release.txt; give its commit too: $0 $TAG <full commit hash>" >&2
    exit 2
fi
[[ "$COMMIT" =~ ^[0-9a-f]{40}$ ]] || { echo "The commit for SillyTavern $TAG must be a full 40-character hash (runtime/st-release.txt: <tag> <commit>)" >&2; exit 2; }
ASSETS="$ROOT/app/src/main/assets"
WORK="$(mktemp -d "${TMPDIR:-/tmp}/st-bundle.XXXXXX")"
trap 'rm -rf -- "$WORK"' EXIT
[ -f "$ASSETS/THIRD_PARTY_NOTICES.txt" ] || { echo "Run tools/stage_official_runtime.sh first" >&2; exit 1; }

echo "== SillyTavern $TAG"
git clone -q --depth 1 --branch "$TAG" https://github.com/SillyTavern/SillyTavern.git "$WORK/src"
GOT="$(git -C "$WORK/src" rev-parse HEAD)"
if [ "$GOT" != "$COMMIT" ]; then
    echo "SillyTavern $TAG is at commit $GOT, but the pin is $COMMIT. Not building it." >&2
    exit 1
fi
ST_REV="$(git -C "$WORK/src" rev-parse --short HEAD)"
(cd "$WORK/src" && npm ci --no-audit --no-fund --ignore-scripts >/dev/null)

mkdir -p "$WORK/st"
git -C "$WORK/src" archive HEAD | tar -x -C "$WORK/st"
PATCH_ID=""
for patch in "$ROOT"/patches/*.patch; do
    [ -f "$patch" ] || continue
    (cd "$WORK/st" && patch -p1 --dry-run --quiet --forward < "$patch" >/dev/null 2>&1) \
        || { echo "Patch $(basename "$patch") does not apply to SillyTavern $TAG" >&2; exit 1; }
    (cd "$WORK/st" && patch -p1 --quiet --forward < "$patch")
    echo "   patched $(basename "$patch")"
    PATCH_ID="$PATCH_ID$(sha256sum "$patch" | cut -c1-4)"
done
[ -n "$PATCH_ID" ] && ST_REV="$ST_REV+p$PATCH_ID"
ST_VER="$(python3 -I -c 'import json,sys;print(json.load(open(sys.argv[1]))["version"])' "$WORK/st/package.json")"

# Same trimming as tools/prepare.sh
cp -a "$WORK/src/node_modules" "$WORK/st/"
(cd "$WORK/st" && npm prune --omit=dev --no-audit --no-fund --offline >/dev/null)
find "$WORK/st/node_modules" -type d -name .bin -prune -exec rm -rf {} +
find "$WORK/st/node_modules" -type f \( -name '*.map' -o -name '*.d.ts' -o -name '*.d.mts' -o -name '*.d.cts' \
    -o -iname 'readme*' -o -iname 'changelog*' -o -iname 'history.md' \) -delete
rm -rf "$WORK/st/tests" "$WORK/st/colab" "$WORK/st/docker" "$WORK/st/.github"
find "$WORK/st/plugins" -mindepth 1 -maxdepth 1 -type d -exec rm -rf {} + 2>/dev/null || true
if find "$WORK/st/node_modules" -name '*.node' | grep -q .; then
    echo "Native modules found; they would not run on Android:" >&2
    find "$WORK/st/node_modules" -name '*.node' >&2
    exit 1
fi
printf '{"version":"%s","revision":"%scl1"}\n' "$ST_VER" "$ST_REV" > "$WORK/st/.taverndroid-bundle.json"

rm -f "$ASSETS/st-bundle.zip"
(cd "$WORK/st" && zip -q -r -9 -y "$ASSETS/st-bundle.zip" .)
printf '%s-%scl1\n' "$ST_VER" "$ST_REV" > "$ASSETS/st-bundle.version"
sed -i -E "s#^SillyTavern [0-9][^ ]* \([^)]*\) and Jiuguan/TavernDroid#SillyTavern $ST_VER ($ST_REV) and Jiuguan/TavernDroid#" \
    "$ASSETS/THIRD_PARTY_NOTICES.txt"
grep -q "^SillyTavern $ST_VER " "$ASSETS/THIRD_PARTY_NOTICES.txt" || { echo "Could not update the SillyTavern line in THIRD_PARTY_NOTICES.txt" >&2; exit 1; }

du -sh "$ASSETS/st-bundle.zip"
echo "Staged SillyTavern $(cat "$ASSETS/st-bundle.version")"
