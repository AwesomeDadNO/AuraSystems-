#!/usr/bin/env bash
set -euo pipefail

BASE_REF="${BASE_REF:-origin/main}"
while [ "$#" -gt 0 ]; do
  case "$1" in
    --base)
      if [ "$#" -lt 2 ]; then
        echo "error: --base requires a git ref argument" >&2
        exit 2
      fi
      BASE_REF="$2"
      shift 2
      ;;
    *)
      echo "error: unknown argument '$1'" >&2
      exit 2
      ;;
  esac
done

if [ "${SKIP_CHANGELOG:-false}" = "true" ]; then
  echo "SKIP_CHANGELOG=true set via approved CI exception label; skipping changelog gate."
  exit 0
fi

REPO_ROOT="$(git rev-parse --show-toplevel)"
cd "$REPO_ROOT"

if ! git rev-parse --verify "$BASE_REF" >/dev/null 2>&1; then
  if git rev-parse --verify "HEAD~1" >/dev/null 2>&1; then
    BASE_REF="HEAD~1"
  else
    echo "error: base ref '$BASE_REF' not found and HEAD~1 unavailable" >&2
    exit 2
  fi
fi

CHANGED_FILES="$(git diff --name-only "$BASE_REF"...HEAD)"
if [ -z "$CHANGED_FILES" ]; then
  echo "No committed diff against $BASE_REF; changelog check passed."
  exit 0
fi

is_exempt_doc_file() {
  case "$1" in
    *.md|*.MD|*.rtf|*/docs/*|docs/*|.gitignore|LICENSE|LICENSE.*)
      return 0
      ;;
    *)
      return 1
      ;;
  esac
}

PROD_CHANGED=0
ROOT_CHANGELOG_CHANGED=0
AURASERVER_CHANGELOG_CHANGED=0
NON_AURASERVER_PROD_CHANGED=0

while IFS= read -r file; do
  [ -z "$file" ] && continue
  if [ "$file" = "CHANGELOG.md" ]; then
    ROOT_CHANGELOG_CHANGED=1
  elif [ "$file" = "AuraServer/CHANGELOG.md" ]; then
    AURASERVER_CHANGELOG_CHANGED=1
  fi

  if ! is_exempt_doc_file "$file"; then
    PROD_CHANGED=1
    case "$file" in
      AuraServer/*) ;;
      *) NON_AURASERVER_PROD_CHANGED=1 ;;
    esac
  fi
done <<< "$CHANGED_FILES"

if [ "$PROD_CHANGED" -eq 0 ]; then
  echo "Documentation-only diff against $BASE_REF; changelog gate exempted."
  exit 0
fi

if [ "$ROOT_CHANGELOG_CHANGED" -eq 0 ]; then
  if [ "$NON_AURASERVER_PROD_CHANGED" -eq 1 ] || [ "$AURASERVER_CHANGELOG_CHANGED" -eq 0 ]; then
    echo "FAIL: Production files changed relative to $BASE_REF without a CHANGELOG.md update." >&2
    echo "Required: Update CHANGELOG.md (and AuraServer/CHANGELOG.md for AuraServer changes) under '## [Unreleased]'." >&2
    exit 1
  fi
fi

validate_changelog_file() {
  local path="$1"
  if [ ! -f "$path" ]; then
    echo "FAIL: Expected $path to exist." >&2
    exit 1
  fi
  if ! grep -Eq '^## \[Unreleased\]' "$path"; then
    echo "FAIL: $path is missing '## [Unreleased]' Keep a Changelog header." >&2
    exit 1
  fi
  if ! grep -Eq '^### (Added|Changed|Fixed|Security|Deprecated|Removed)' "$path"; then
    echo "FAIL: $path is missing Keep a Changelog category headings (Added/Changed/Fixed/Security/Deprecated/Removed)." >&2
    exit 1
  fi
  local added_lines
  added_lines="$(git diff "$BASE_REF"...HEAD -- "$path" | grep -E '^\+[^+]' | grep -vcE '^\+\s*$' || true)"
  if [ "${added_lines:-0}" -eq 0 ]; then
    echo "FAIL: $path has no substantive added entries in diff against $BASE_REF." >&2
    exit 1
  fi
}

if [ "$ROOT_CHANGELOG_CHANGED" -eq 1 ]; then
  validate_changelog_file "CHANGELOG.md"
fi
if [ "$AURASERVER_CHANGELOG_CHANGED" -eq 1 ]; then
  validate_changelog_file "AuraServer/CHANGELOG.md"
fi

echo "PASS: Changelog enforcement verified against $BASE_REF."
