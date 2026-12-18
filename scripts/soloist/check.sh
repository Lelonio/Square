#!/usr/bin/env bash
# Looks at Spotify's current Soloist build for Android (arm64) and writes a
# report of what changed for Square: its changelog, any of markers.txt it no
# longer has, and the audio and automix settings added or taken away since
# settings.txt. Usage: check.sh <work dir>; the report is <work dir>/report.md.
set -euo pipefail
export LC_ALL=C
here="$(cd "$(dirname "$0")" && pwd)"
work="$1"
mkdir -p "$work"
url=https://soloist-builds.spotifycdn.com/soloist_release_arm64.tar.gz
curl -fsSL -o "$work/soloist.tar.gz" "$url"
tar -xzf "$work/soloist.tar.gz" -C "$work"
strings -n 4 "$work/soloist" > "$work/strings.txt"
grep -oE '^(audio|automix)\.[a-z0-9_.]+$' "$work/strings.txt" | sort -u > "$work/settings.txt"

{
  echo "Last-Modified: $(curl -fsSI "$url" | tr -d '\r' | awk -F': ' 'tolower($1)=="last-modified"{print $2}')"
  echo
  echo "## Missing what Square reads"
  missing=0
  while IFS= read -r m; do
    [[ -z "$m" || "$m" == \#* ]] && continue
    if ! grep -qF -- "$m" "$work/strings.txt"; then echo "- \`$m\`"; missing=1; fi
  done < "$here/markers.txt"
  [[ $missing == 0 ]] && echo "Nothing: everything Square reads is still there."
  echo
  echo "## Features Square waits for"
  echo
  echo "Text matching scripts/soloist/watch.txt, which may mean a feature has reached Soloist:"
  found=0
  while IFS= read -r w; do
    [[ -z "$w" || "$w" == \#* ]] && continue
    hits=$(grep -iE -- "$w" "$work/strings.txt" | sort -u | head -20 || true)
    if [[ -n "$hits" ]]; then
      echo; echo "\`$w\`:"; echo '```'; echo "$hits"; echo '```'; found=1
    fi
  done < "$here/watch.txt"
  [[ $found == 0 ]] && echo "None yet."
  echo
  echo "## Settings added"
  comm -13 "$here/settings.txt" "$work/settings.txt" | sed 's/^/- `/; s/$/`/'
  echo
  echo "## Settings taken away"
  comm -23 "$here/settings.txt" "$work/settings.txt" | sed 's/^/- `/; s/$/`/'
  echo
  echo "## Changelog"
  cat "$work/CHANGELOG.md" 2>/dev/null || echo "None in the archive."
} > "$work/report.md"
echo "missing=$missing" > "$work/result"
