#!/bin/bash
# Installs Android SDK packages. The Android SDK licence is the only one agreed to; a package under any other licence stops the build.
set -o pipefail
M="$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager"
asked=$("$M" "$@" < /dev/null 2>&1 | grep -oE '^License [a-z0-9-]+' | sort -u)
other=$(echo "$asked" | grep -vxE 'License android-sdk-license|')
if [ -n "$other" ]; then echo "not agreed to: $other"; exit 1; fi
yes | "$M" "$@" 2>&1 | tail -2
for p in "$@"; do [ -d "$ANDROID_HOME/${p//;//}" ] || { echo "$p was not installed"; exit 1; }; done
