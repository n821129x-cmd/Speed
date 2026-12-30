#!/bin/bash
# 省電實測：和舊版比較停車時的重畫次數與 CPU，再實際停 15 分鐘看會不會自動結束
exec </dev/null
P=tw.tcri.speedcam; A="$P/.MainActivity"
say(){ echo "## $*"; }
box(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; python3 - "$1" <<'PY'
import re,sys
for m in re.finditer(r'<node [^>]*>',open('/tmp/u.xml',encoding='utf-8').read()):
    if re.search(r'text="[^"]*(%s)'%sys.argv[1],m.group(0)): print(*re.findall(r'\d+',re.search(r'bounds="([^"]*)"',m.group(0)).group(1))); break
PY
}
fg(){ adb shell dumpsys activity services $P | grep -c "isForeground=true"; }
frames(){ adb shell dumpsys gfxinfo $P | grep -m1 "Total frames rendered" | grep -oE "[0-9]+"; }
ticks(){ adb shell "cat /proc/\$(pidof $P)/stat" | awk '{print $14+$15}'; }
screen(){ adb shell dumpsys window windows | grep -A12 "$P/$P.MainActivity" | grep -c KEEP_SCREEN_ON; }
car(){ adb shell content call --uri content://androidx.car.app.connection --method set --arg $1 >/dev/null; adb shell am broadcast -a androidx.car.app.connection.action.CAR_CONNECTION_UPDATED >/dev/null; }
measure(){ # $1 說明
  adb shell dumpsys gfxinfo $P reset >/dev/null; local c=$(ticks); sleep 40; echo "$1：40 秒重畫 $(frames) 次，CPU $(( $(ticks)-c )) 格（1 格 = 0.01 秒）"; }

adb shell settings put global hide_error_dialogs 1; adb shell settings put secure location_mode 3
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >/dev/null
python3 - <<'PY' & F=$!
import subprocess,time
while True: subprocess.run(['adb','emu','geo','fix','121.32509','24.9583','10','10','0'],stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL); time.sleep(1)
PY
for v in old new; do
  say "$([ $v = old ] && echo 舊版 build 25 || echo 新版)"
  adb uninstall $P >/dev/null 2>&1
  adb install $([ $v = old ] && echo /tmp/old.apk || echo app/build/outputs/apk/debug/app-debug.apk) | tail -1
  for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; done
  adb shell appops set $P SYSTEM_ALERT_WINDOW allow; car 0
  adb shell input keyevent HOME; sleep 6; adb logcat -c
  T0=$(date +%s); adb shell am start -W -n $A --ez start true >/dev/null; sleep 20; echo "前景服務 $(fg)"
  measure "停著，App 開著"
  echo "手機螢幕常亮：$(screen)"
  adb shell input keyevent HOME; sleep 4; measure "停著，只有膠囊"
  if [ $v = new ]; then
    adb shell am start -n $A >/dev/null; sleep 3; car 2; sleep 4; echo "接上車機後手機螢幕常亮：$(screen)，前景服務 $(fg)"
    car 0; sleep 16; echo "拔線 16 秒後前景服務 $(fg)"
    say "停著不動，等自動結束"
    adb shell am start -W -n $A --ez start true >/dev/null; T0=$(date +%s); sleep 3; adb shell input keyevent HOME; echo "重新啟動，前景服務 $(fg)"
    for k in $(seq 1 114); do sleep 10; [ "$(fg)" = 0 ] && break; done
    echo "停了 $(( $(date +%s)-T0 )) 秒，前景服務 $(fg)"; adb logcat -d -s SpeedCam:I | grep -E "停著" | tail -2
    adb shell dumpsys notification --noredact | grep -A40 "pkg=$P" | grep -E "android.title|android.text=" | head -4
    adb shell cmd statusbar expand-notifications; sleep 3
    read a b c d <<< "$(box '測速提醒已自動結束')"; [ -n "$a" ] && adb shell input tap $(( (a+c)/2 )) $(( (b+d)/2 )); sleep 5
    echo "點通知後前景服務 $(fg)"
  fi
  adb shell am force-stop $P
done
kill $F
say "閃退"; adb logcat -d -b crash | grep -A10 "$P" | head -30
exit 0
