`test.jks` signs the test APKs so each build installs over the last one. It is not a release key: anyone with this
repository can sign with it.

When the repository has the secret `SIGN_SECRET` (at least 30 random characters, kept by the owner), `tools/sign_apk.sh`
makes the private key from it and signs with that. The APK also carries the test key's proof that the new key takes
over, so a phone with a test build updates in place and keeps its projects. After that it takes no build signed with the
test key. The key is the same for the same secret, so losing the secret means losing the key: the owner keeps a copy.
