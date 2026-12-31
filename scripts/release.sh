#!/usr/bin/env bash
# Publishes the version in app/build.gradle.kts as a GitHub release. Commit and push main first.
# Asks for the release key's passphrase first, then needs nobody: GitHub builds the APK, and this
# checks where it came from, signs it here and uploads it.
# Usage: scripts/release.sh "<release notes>"
set -euo pipefail
cd "$(dirname "$0")/.."

notes=${1:?Usage: scripts/release.sh "<release notes>"}
repo=w1b/OpenAndroidAssistant
version=$(sed -n 's/^val appVersion = "\(.*\)"$/\1/p' app/build.gradle.kts)
tag=v$version

fail() { echo "$1" >&2; exit 1; }
[[ -n $version ]] || fail "No appVersion in app/build.gradle.kts"
[[ -f scripts/release-certificate.sha256 ]] || fail "No scripts/release-certificate.sha256"
git fetch --quiet origin main --tags
git diff --quiet HEAD || fail "There are uncommitted changes"
[[ $(git rev-parse HEAD) == "$(git rev-parse origin/main)" ]] || fail "HEAD is not what's on origin/main"
! gh release view "$tag" --repo "$repo" &>/dev/null || fail "$tag is already released"

# Before the tag goes up, so a wrong passphrase leaves nothing behind. Never exported or written down.
passphrase=$(scripts/ask-passphrase.sh "Release $tag")

# A lightweight tag, since an annotated one would record who made it and their time zone.
if git rev-parse --quiet --verify "refs/tags/$tag" >/dev/null; then
  [[ $(git rev-parse "$tag^{commit}") == "$(git rev-parse HEAD)" ]] || fail "$tag points at another commit"
else
  git tag --no-sign "$tag"
fi
git push --quiet origin "refs/tags/$tag"

echo "Waiting for GitHub to build $tag"
for _ in {1..30}; do
  run=$(gh run list --repo "$repo" --workflow release.yml --event push --branch "$tag" --commit "$(git rev-parse HEAD)" --limit 1 --json databaseId --jq '.[].databaseId')
  [[ -z $run ]] || break
  sleep 5
done
[[ -n $run ]] || fail "The build never started"
gh run watch "$run" --repo "$repo" --exit-status --interval 30 >/dev/null || fail "The build failed: gh run view $run --repo $repo --log-failed"

work=$(mktemp -d "${XDG_CACHE_HOME:-$HOME/.cache}/oaa-release.XXXXXX")
trap 'rm -rf "$work"' EXIT
gh run download "$run" --repo "$repo" --name unsigned-apk --dir "$work"
gh attestation verify "$work/unsigned.apk" --repo "$repo" --source-ref "refs/tags/$tag" \
  --source-digest "$(git rev-parse HEAD)" --signer-workflow "$repo/.github/workflows/release.yml" >/dev/null

apk=$work/OpenAndroidAssistant-$tag.apk
scripts/sign-apk.sh --passphrase-stdin "$work/unsigned.apk" "$apk" <<<"$passphrase"

# Not a pre-release: Obtainium and the README's download link skip those.
gh release create "$tag" "$apk" --repo "$repo" --verify-tag --title "$tag" --notes "$notes"
