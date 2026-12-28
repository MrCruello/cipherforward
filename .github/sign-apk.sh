#!/usr/bin/env bash
# Signs an APK with the permanent key: sign-apk.sh <unsigned.apk> <signed.apk>
# Reads ANDROID_KEYSTORE_BASE64 and ANDROID_KEYSTORE_PASSWORD. Leaves no output file behind if anything fails.
set -euo pipefail
in=$1 out=$2
for name in ANDROID_KEYSTORE_BASE64 ANDROID_KEYSTORE_PASSWORD; do
    if [ -z "${!name:-}" ]; then
        echo "::error::The secret $name is missing. See RELEASING.md."
        exit 1
    fi
done
apksigner=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner

umask 077
work=$(mktemp -d "${RUNNER_TEMP:-/tmp}/sign.XXXXXX")
trap 'rm -rf "$work"' EXIT
if ! printf %s "$ANDROID_KEYSTORE_BASE64" | base64 --decode --ignore-garbage > "$work/key.p12"; then
    echo "::error::ANDROID_KEYSTORE_BASE64 is not valid base64."
    exit 1
fi
if ! "$apksigner" sign --ks "$work/key.p12" --ks-type PKCS12 --ks-pass env:ANDROID_KEYSTORE_PASSWORD \
        --out "$work/signed.apk" "$in"; then
    echo "::error::Signing failed. Check the key file and its password."
    exit 1
fi
"$apksigner" verify --print-certs "$work/signed.apk"
install -m 644 "$work/signed.apk" "$out"
