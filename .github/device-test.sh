#!/bin/bash
# Install by hand (not connectedAndroidTest), so the screenshots are still there afterwards.
chmod +x gradlew
./gradlew assembleDebug assembleDebugAndroidTest --no-daemon -q || exit 1
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb logcat -c
adb shell am instrument -w com.pol.translator.test/androidx.test.runner.AndroidJUnitRunner | tee result.txt
mkdir -p screens
adb pull /sdcard/Android/data/com.pol.translator/files/. screens/
adb logcat -d > screens/logcat.txt
python3 .github/online-check.py
cp result.txt screens/
grep -q "^OK (" result.txt
