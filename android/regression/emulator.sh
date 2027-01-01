#!/usr/bin/env bash
set -euo pipefail
[[ "$GITHUB_ACTIONS" == true && "$(adb shell getprop ro.kernel.qemu | tr -d '\r')" == 1 ]]
runner=com.audiobookshelf.app.debug.test/androidx.test.runner.AndroidJUnitRunner
adb install -t "$RUNNER_TEMP/old.apk"
adb install -t android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w "$runner" | tee "$RUNNER_TEMP/control.txt"
grep -F 'WRONG_BOOK_REGRESSION expected:<[second]> but was:<[first]>' "$RUNNER_TEMP/control.txt"
adb uninstall com.audiobookshelf.app.debug
adb install -t android/app/build/outputs/apk/debug/app-debug.apk
adb shell am instrument -w "$runner" | tee "$RUNNER_TEMP/results.txt"
grep -E '^OK \([1-9][0-9]* tests?\)' "$RUNNER_TEMP/results.txt"
