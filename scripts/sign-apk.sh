#!/usr/bin/env bash
# Signs an APK with the release key, asking for its passphrase in gpg's popup.
# Usage: scripts/sign-apk.sh <unsigned.apk> <signed.apk>
set -euo pipefail
cd "$(dirname "$0")/.."

in=$1 out=$2
keystore=${OAA_KEYSTORE:-$HOME/.android/oaa-release.p12}
certificate=$(<scripts/release-certificate.sha256)
sdk=${ANDROID_HOME:-$(sed -n 's/^sdk\.dir=//p' local.properties)}
apksigner=$(printf '%s\n' "$sdk"/build-tools/*/apksigner | sort -V | tail -1)

# X: gpg-agent neither looks up nor remembers this passphrase.
answer=$(gpg-connect-agent "GET_PASSPHRASE --data X X Passphrase: Sign+$(basename "$out")+for+release" /bye)
passphrase=$(sed -n 's/^D //p' <<<"$answer")
[[ -n $passphrase ]] || { echo "No passphrase given: $answer" >&2; exit 1; }
# gpg-agent percent-escapes the reply.
passphrase=${passphrase//\\/\\\\}
passphrase=$(printf '%b' "${passphrase//%/\\x}")

rm -f "$out"
"$apksigner" sign --ks "$keystore" --ks-type PKCS12 --ks-pass stdin --v1-signing-enabled false \
  --v2-signing-enabled true --v3-signing-enabled true --v4-signing-enabled false \
  --in "$in" --out "$out" <<<"$passphrase"

# An APK signed with any other key could never update an installed one.
signed_by=$("$apksigner" verify --print-certs "$out" | sed -n 's/^.*certificate SHA-256 digest: //p')
if [[ $signed_by != "$certificate" ]]; then
  rm -f "$out"
  echo "Signed by $signed_by instead of $certificate" >&2
  exit 1
fi
