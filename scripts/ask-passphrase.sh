#!/usr/bin/env bash
# Asks for the release key's passphrase in gpg's popup, checks that it opens the key, and prints it.
# Usage: scripts/ask-passphrase.sh "<what it's for>"
set -euo pipefail
cd "$(dirname "$0")/.."

for_what=${1:?Usage: scripts/ask-passphrase.sh "<what it's for>"}
keystore=${OAA_KEYSTORE:-$HOME/.android/oaa-release.p12}
certificate=$(<scripts/release-certificate.sha256)
[[ -f $keystore ]] || { echo "No release key at $keystore" >&2; exit 1; }

error=X
for _ in 1 2 3; do
  # The first X: gpg-agent neither looks up nor remembers this passphrase.
  answer=$(gpg-connect-agent "GET_PASSPHRASE --data X $error Passphrase: ${for_what// /+}" /bye)
  passphrase=$(sed -n 's/^D //p' <<<"$answer")
  [[ -n $passphrase ]] || { echo "No passphrase given: $answer" >&2; exit 1; }
  # gpg-agent percent-escapes the reply.
  passphrase=${passphrase//\\/\\\\}
  passphrase=$(printf '%b' "${passphrase//%/\\x}")

  if listing=$(LC_ALL=C keytool -J-Duser.language=en -list -v -keystore "$keystore" -storetype PKCS12 <<<"$passphrase" 2>/dev/null); then
    # An APK signed with any other key could never update an installed one.
    found=$(sed -n 's/^.*SHA256: //p' <<<"$listing" | tr -d ':' | tr '[:upper:]' '[:lower:]')
    grep -qxF "$certificate" <<<"$found" || { echo "$keystore is not the release key" >&2; exit 1; }
    printf '%s\n' "$passphrase"
    exit
  fi
  error=Wrong+passphrase,+try+again
done
echo "That passphrase doesn't open $keystore" >&2
exit 1
