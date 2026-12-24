`test.jks` signs the test APKs so each build installs over the last one. It is not a release key: anyone with this
repository can sign with it. Make a separate key, kept out of git, before publishing the app anywhere.
