#!/usr/bin/env bash
# Commits a CI log (last 600 lines + error lines) to the ci-logs branch so it can be read through the contents API.
set -u
# Fallback: errors as annotations (readable through the check-runs API even if the push below fails).
msg="$(grep -nE "FAILED|error:|e: |What went wrong|Could not|Exception|rror" "$1" | head -12 | cut -c1-300 | sed ':a;N;$!ba;s/\n/%0A/g')"
echo "::error title=ci-log::${msg}"
f="$1"; name="$(basename "$f" .log)"
tmp="$(mktemp -d)"
{
  echo "run: $GITHUB_RUN_ID  sha: $GITHUB_SHA  job: $GITHUB_JOB"
  echo "=== errors ==="; grep -nE "FAILED|error:|e: |What went wrong|Could not|Exception|rror" "$f" | head -80
  echo "=== tail ==="; tail -n 600 "$f"
} | sed -E 's/gsk_[A-Za-z0-9]+/[redacted]/g; s/AQ\.[A-Za-z0-9_.-]{12,}/[redacted]/g; s/sk-[A-Za-z0-9_-]{16,}/[redacted]/g; s/ghp_[A-Za-z0-9]+/[redacted]/g' > "$tmp/$name.txt"
git config --global user.email ci@local; git config --global user.name ci
url="https://x-access-token:${GITHUB_TOKEN}@github.com/${GITHUB_REPOSITORY}.git"
rm -rf /tmp/logs && (git clone --depth 1 -b ci-logs "$url" /tmp/logs 2>/dev/null || (mkdir /tmp/logs && cd /tmp/logs && git init -q -b ci-logs && git remote add origin "$url"))
cp "$tmp/$name.txt" /tmp/logs/
shift
for extra in "$@"; do [ -f "$extra" ] && cp "$extra" /tmp/logs/; done
cd /tmp/logs && git add -A && git commit -qm "log $name $GITHUB_RUN_ID"
for n in 1 2 3 4 5 6 7 8; do
  git push -q origin ci-logs && exit 0
  git fetch -q origin ci-logs && (git rebase -q origin/ci-logs || git rebase --abort)
  sleep $((n * 2))
done
exit 1
