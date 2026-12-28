#!/usr/bin/env bash
# Builds and signs the plugin for the Marketplace. Creates the signing key on the first run.
# The key stays outside the repository. The password is only typed in, and is never saved.
set -euo pipefail
cd "$(dirname "$0")/.."

dir="${SIGNING_DIR:-$HOME/.config/ubiquitous-language-signing}"
key="$dir/private.pem" cert="$dir/chain.crt"

# Without the Google app, the released plugin could not use Google Sheets
[[ -s google-oauth.properties ]] || { echo "google-oauth.properties is missing. See CONTRIBUTING.md." >&2; exit 1; }

read -rsp "Signing password: " PRIVATE_KEY_PASSWORD; echo
[[ ${#PRIVATE_KEY_PASSWORD} -ge 8 ]] || { echo "Use at least 8 characters." >&2; exit 1; }
export PRIVATE_KEY_PASSWORD

if [[ ! -e "$key" && ! -e "$cert" ]]; then
    read -rsp "No key yet. Type the password again to create one: " again; echo
    [[ "$again" == "$PRIVATE_KEY_PASSWORD" ]] || { echo "The passwords differ." >&2; exit 1; }
    umask 077
    mkdir -p "$dir"
    # Works with the LibreSSL that comes with macOS too, which has no -quiet
    # Move the files into place only when both exist, so that a failure leaves nothing half made
    temp="$(mktemp -d "$dir/new.XXXXXX")"
    trap 'rm -rf "$temp"' EXIT
    openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:4096 -aes-256-cbc \
        -pass env:PRIVATE_KEY_PASSWORD -out "$temp/private.pem" 2> "$temp/log" \
        || { cat "$temp/log" >&2; exit 1; }
    openssl req -new -x509 -days 3650 -subj "/CN=sangcheolme" \
        -key "$temp/private.pem" -passin env:PRIVATE_KEY_PASSWORD -out "$temp/chain.crt"
    mv "$temp/private.pem" "$key"
    mv "$temp/chain.crt" "$cert"
    echo "Created a key in $dir. Back up this folder and the password."
fi

openssl pkey -in "$key" -passin env:PRIVATE_KEY_PASSWORD -noout 2>/dev/null || { echo "Wrong password." >&2; exit 1; }
CERTIFICATE_CHAIN="$(cat "$cert")" PRIVATE_KEY="$(cat "$key")"
export CERTIFICATE_CHAIN PRIVATE_KEY
# No daemon and no configuration cache, so that the password does not outlive this command
./gradlew --no-daemon --no-configuration-cache -PgoogleApp signPlugin verifyPluginSignature "$@"
ls -1t build/distributions/*-signed.zip | head -1
