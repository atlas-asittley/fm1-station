#!/usr/bin/env bash
# Build, then publish a GitHub release the app's "Install update" finds. Usage: ./publish.sh "what's new"
set -euo pipefail
cd "$(dirname "$0")"
./build.sh
name=$(grep -o 'versionName="[^"]*"' AndroidManifest.xml | cut -d'"' -f2)
apk="build/FM-1-Station-$name.apk"
git diff --quiet && git diff --cached --quiet || { echo "commit first" >&2; exit 1; }
git tag -f "v$name" && git push -q origin main "v$name" -f
gh release create "v$name" "$apk" --title "FM-1 Station $name" --notes "${1:-}"
