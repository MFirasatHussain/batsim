#!/bin/bash
# Installs the app on a running emulator, plays the 3-shot clip and checks that it finds all three.
set -e
PKG=com.mfirasat.netshot; DIR=/sdcard/Android/data/$PKG/files
adb install -r "${1:-app/build/outputs/apk/fast/app-fast.apk}"
adb shell am start -W -n $PKG/nets.app.MainActivity; sleep 5
adb exec-out screencap -p > screen_home.png || true
adb push testdata/reel1080_short.mp4 $DIR/reel1080_short.mp4
adb shell rm -f $DIR/result.txt; adb shell am force-stop $PKG
adb shell am start -W -n $PKG/nets.app.MainActivity --es clip reel1080_short.mp4
for i in $(seq 60); do
    sleep 5
    if adb logcat -d -s NetShot | grep -q "FAILED"; then break; fi
    if adb logcat -d -s NetShot | grep -q "DONE"; then
        sleep 2; adb exec-out screencap -p > screen_done.png || true
        adb shell cat $DIR/result.txt | tee result.txt
        grep -q " 3 shots" result.txt && { echo "PASS"; exit 0; }
        echo "FAIL: expected 3 shots"; exit 1
    fi
done
echo "FAIL: it never finished"; adb logcat -d -s NetShot AndroidRuntime; exit 1
