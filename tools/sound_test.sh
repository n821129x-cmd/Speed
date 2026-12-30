#!/bin/bash
# 提示音實測：音樂多久恢復、啟動時背景計算用多少 CPU、主執行緒有沒有卡住。新版與 /tmp/prev（指定的舊提交）各跑一次
exec </dev/null
P=tw.tcri.speedcam; D=app/build/outputs/apk
adb root >/dev/null; sleep 3; adb wait-for-device; adb shell settings put global hide_error_dialogs 1; adb shell settings put secure location_mode 3
adb shell input keyevent HOME; sleep 25
for v in prev new; do
  R=$([ $v = prev ] && echo /tmp/prev || echo .); [ -d "$R/$D" ] || continue
  echo "## $v"
  adb uninstall $P >/dev/null 2>&1; adb uninstall $P.test >/dev/null 2>&1
  adb install $R/$D/debug/app-debug.apk | tail -1; adb install -t $R/$D/androidTest/debug/app-debug-androidTest.apk | tail -1
  for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; done
  for k in 1 2 3; do
    adb shell am force-stop $P; sleep 2; adb shell am start -W -n $P/.MainActivity | grep TotalTime
    for s in 2 5 10 20; do sleep $(( s==2 ? 2 : s==5 ? 3 : s==10 ? 5 : 10 )); echo "  開 App 後 $s 秒：CPU $(adb shell "cat /proc/\$(pidof $P)/stat" | awk '{print $14+$15}') 格"; done
  done
  adb shell am force-stop $P; adb logcat -c
  ( while true; do p=$(adb shell pidof $P); [ -n "$p" ] && { echo "@@ $(adb shell date +%H:%M:%S.%N | cut -c1-12)"; adb shell debuggerd -j $p 2>/dev/null | awk '/^"/{keep=/^"main"/||/^"Thread-/} keep' | grep -E '^"|^  at|waiting|locked' | head -40; }; sleep 1.5; done ) > /tmp/stacks-$v.txt 2>&1 & S=$!
  adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | grep -E "^Time|^OK|Test:|Fail|Assertion" | cut -c1-200
  kill $S 2>/dev/null
  adb logcat -d -v time | grep -E "音樂暫停|ALERT|Skipped|Long monitor|Suspend|TestRunner: (started|finished)|AudioTrack|MediaFocusControl|GC freed" | cut -c1-210 | tail -60
  echo "-- 主執行緒取樣（後段）"; tail -260 /tmp/stacks-$v.txt | cut -c1-150
done
exit 0
