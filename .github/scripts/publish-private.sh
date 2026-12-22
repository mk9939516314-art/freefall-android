#!/usr/bin/env bash
# Puts the ENCRYPTED private APK on its own branch (one commit, replaced every build). Never publish the plain APK.
set -eu
f="$1"
url="https://x-access-token:${GITHUB_TOKEN}@github.com/${GITHUB_REPOSITORY}.git"
rm -rf /tmp/pk && mkdir /tmp/pk && cp "$f" /tmp/pk/freefall-private.zip && cd /tmp/pk
echo "$GITHUB_SHA" > SHA.txt
git init -q -b private-apk && git config user.email ci@local && git config user.name ci
git add -A && git commit -qm "encrypted private build $GITHUB_SHA" && git push -q -f "$url" private-apk
