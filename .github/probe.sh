#!/bin/bash
chmod +x gradlew
./gradlew assembleDebug assembleDebugAndroidTest --no-daemon -q || exit 1
adb install -r app/build/outputs/apk/debug/app-debug.apk; adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell mkdir -p /sdcard/Android/data/com.pol.translator/files
adb push clips/0*.pcm /sdcard/Android/data/com.pol.translator/files/ >/dev/null
adb shell dumpsys package com.google.android.googlequicksearchbox | grep versionName
adb shell am instrument -w -e class com.pol.translator.ProbeTest com.pol.translator.test/androidx.test.runner.AndroidJUnitRunner
adb pull /sdcard/Android/data/com.pol.translator/files/probe.txt screens/
