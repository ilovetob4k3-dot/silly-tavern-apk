#!/bin/bash
# Downloads an asset of an official Jiuguan release pinned in runtime/official-release.txt and
# checks it against the SHA-256 pinned there. A release that is not pinned, or a download with any
# other hash, is refused, and nothing is left at <out>.
#
# Usage: tools/fetch_official.sh pin [release-tag]            prints the pin line (default: the first)
#        tools/fetch_official.sh apk|source <out> [release-tag]
# Needs: curl, sha256sum
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
PINS="$ROOT/runtime/official-release.txt"
UPSTREAM="https://github.com/Mtaisha/silly-tavern-apk"
usage() { echo "usage: $0 pin [release-tag] | $0 apk|source <out> [release-tag]" >&2; exit 2; }

KIND="${1:-}"
case "$KIND" in
    pin) WANT="${2:-}" ;;
    apk|source) OUT="${2:-}"; [ -n "$OUT" ] || usage; WANT="${3:-}" ;;
    *) usage ;;
esac

# The tag is only compared with the file's first column; URLs are built from the file alone.
PIN="$(awk -v want="$WANT" '!/^#/ && NF { if (want == "" || $1 == want) { print; exit } }' "$PINS")"
if [ -z "$PIN" ]; then
    echo "Release '${WANT}' is not pinned in runtime/official-release.txt." >&2
    echo "Add a line: <tag> <apk asset> <its sha256> <corresponding-source zip> <its sha256>" >&2
    exit 1
fi
read -r TAG APK APK_SHA SOURCE SOURCE_SHA EXTRA <<< "$PIN"
if [ -z "${SOURCE_SHA:-}" ] || [ -n "${EXTRA:-}" ]; then
    echo "Malformed line in runtime/official-release.txt: $PIN" >&2
    exit 1
fi
if [ "$KIND" = pin ]; then
    echo "$PIN"
    exit 0
fi

if [ "$KIND" = apk ]; then NAME="$APK"; SHA="$APK_SHA"; else NAME="$SOURCE"; SHA="$SOURCE_SHA"; fi
URL="$UPSTREAM/releases/download/$TAG/$NAME"
mkdir -p "$(dirname "$OUT")"
PART="$OUT.part"
rm -f -- "$PART" "$OUT"
echo "== Download $URL" >&2
curl -sfL --retry 3 -o "$PART" "$URL"
GOT="$(sha256sum "$PART" | cut -d' ' -f1)"
if [ "$GOT" != "$SHA" ]; then
    rm -f -- "$PART"
    echo "SHA-256 mismatch for $NAME: runtime/official-release.txt pins $SHA, the download is $GOT. Not using it." >&2
    exit 1
fi
mv -- "$PART" "$OUT"
echo "== $NAME: SHA-256 matches the pin" >&2
