#!/bin/bash
# Signs an APK with the owner's private key, if this build has its secret, and hands over from the public test key:
# a phone with a test build takes the new one as an update and keeps its projects, and takes no test build after it.
set -e
apk=$1
[ -n "$SIGN_SECRET" ] || { echo "no private key: the APK keeps the test key"; exit 0; }
here=$(cd "$(dirname "$0")/.." && pwd)
tool=$(ls -d "$ANDROID_HOME"/build-tools/*/ | sort -V | tail -1)apksigner
keys=$(mktemp -d)
trap 'rm -rf "$keys"' EXIT
python3 "$here/tools/private_key.py" "$keys"
old=(--ks "$here/signing/test.jks" --ks-key-alias test --ks-pass pass:testbuild --key-pass pass:testbuild)
new=(--key "$keys/key.pk8" --cert "$keys/cert.der")
"$tool" rotate --out "$keys/lineage" --old-signer "${old[@]}" --new-signer "${new[@]}"
"$tool" sign --min-sdk-version 33 --rotation-min-sdk-version 28 --v1-signing-enabled false --v2-signing-enabled true --v3-signing-enabled true \
  --lineage "$keys/lineage" "${old[@]}" --next-signer "${new[@]}" "$apk"
"$tool" verify --min-sdk-version 33 --print-certs "$apk"
