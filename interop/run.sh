#!/usr/bin/env bash
# Checks that independent OpenPGP programs can decrypt what CipherForward encrypts.
# Needs JDK, Go and GnuPG.
set -euo pipefail
cd "$(dirname "$0")/.."
work=$(mktemp -d); export GNUPGHOME="$work/gnupg"; mkdir -m 700 "$GNUPGHOME"
trap 'gpgconf --kill all 2>/dev/null || true; rm -rf "$work"' EXIT
v=$PWD/core/src/test/resources/vectors
printf 'Interop test: h\xc3\xa9llo\r\n%s\r\n' "$(head -c 20000 /dev/urandom | base64 -w 76)" > "$work/plain"

# GnuPG keys: v4 with classical algorithms.
gpg --batch -q --passphrase '' --quick-gen-key rsa3072@example.org rsa3072 cert never 2>/dev/null
fpr=$(gpg --batch --with-colons -k rsa3072@example.org | awk -F: '/^fpr/ {print $10; exit}')
gpg --batch -q --passphrase '' --quick-add-key "$fpr" rsa3072 encr never
gpg --batch -q --passphrase '' --quick-gen-key future-default@example.org future-default default never 2>/dev/null
for alg in rsa3072 future-default; do gpg --armor --export "$alg@example.org" > "$work/$alg.pub"; done

pairs=(rfc9580-A.3:rfc9580-A.4 rfc9980-A.1.2:rfc9980-A.1.1 rfc9980-A.2.2:rfc9980-A.2.1 rfc9980-A.3.2:rfc9980-A.3.1
  rfc9980-A.4.2:rfc9980-A.4.1 rfc9980-A.5.2:rfc9980-A.5.1 rfc9980-A.6.2:rfc9980-A.6.1 rfc9980-A.7.2:rfc9980-A.7.1)
enc=(); dec=()
for p in "${pairs[@]}"; do
  enc+=("$v/${p%:*}-public.asc" "$work/plain" "$work/${p%:*}.msg")
  dec+=("$v/${p#*:}-private.asc" "$work/${p%:*}.msg")
done
for alg in rsa3072 future-default; do enc+=("$work/$alg.pub" "$work/plain" "$work/$alg.msg"); done

cp=$(./gradlew -q :core:testClasspath 2>/dev/null | sed -n 's/^CP=//p')
java -cp "$cp" org.cipherforward.core.InteropTool "${enc[@]}"

echo "== ProtonMail go-crypto (v6 and post-quantum)"
(cd interop && go run . "$work/plain" "${dec[@]}")
echo "== GnuPG (v4 classical)"
for alg in rsa3072 future-default; do
  gpg --batch -q -d "$work/$alg.msg" 2>/dev/null | cmp - "$work/plain" && echo "ok   $alg"
done
