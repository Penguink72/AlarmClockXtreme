#!/usr/bin/env bash
# One version source; no overwrite of a published preview, including an equal version.
set -euo pipefail
version="${1:-}"
if [[ ! "$version" =~ ^[1-9][0-9]{0,8}$ ]]; then
  echo "Invalid preview versionCode: $version" >&2
  exit 1
fi
# Query both tags and releases, including prereleases, without relying on latest.
tags="$(gh api --paginate "repos/${GITHUB_REPOSITORY}/tags?per_page=100" --jq '.[].name')"
releases="$(gh api --paginate "repos/${GITHUB_REPOSITORY}/releases?per_page=100" --jq '.[].tag_name')"
highest=0
while IFS= read -r tag; do
  if [[ "$tag" =~ ^s3-s4-debug-v([1-9][0-9]{0,8})-[0-9a-fA-F]+$ ]]; then
    n="${BASH_REMATCH[1]}"
    if (( n > highest )); then highest="$n"; fi
  fi
done <<< "$tags"$'\n'"$releases"
if (( version <= highest )); then
  echo "Preview versionCode $version must exceed existing preview $highest. Never overwrite a published APK." >&2
  exit 1
fi
echo "Preview versionCode $version exceeds existing preview $highest."
