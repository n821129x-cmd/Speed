#!/bin/bash
# 在模擬器安裝 App，餵入國1南向的行車軌跡，檢查服務、告警與 Android Auto 媒體卡片
P=tw.tcri.speedcam; O=docs/screenshots; mkdir -p $O; LOG=$O/test.log; : > $LOG
shot(){ adb exec-out screencap -p > /tmp/s.png; python3 -c "
import subprocess;subprocess.run(['convert','/tmp/s.png','-resize','540x','$O/$1.png'])"; }
which convert >/dev/null || sudo apt-get install -qq -y imagemagick >/dev/null
adb install -r app/build/outputs/apk/debug/app-debug.apk | tee -a $LOG
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; done
adb shell appops set $P SYSTEM_ALERT_WINDOW allow
adb shell settings put secure location_mode 3
adb logcat -c
adb shell am start -W -n $P/.MainActivity | tee -a $LOG; sleep 4; shot 01-home
tap(){ # 依文字或描述點按
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
  python3 - "$1" <<'PY'
import re,sys
s=open('/tmp/u.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>',s):
    n=m.group(0)
    if f'text="{sys.argv[1]}"' in n or f'resource-id="tw.tcri.speedcam:id/{sys.argv[1]}"' in n:
        a=list(map(int,re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1)))); print(*a); break
PY
}
read x0 y0 x1 y1 <<< "$(tap slide)"; echo "slide $x0 $y0 $x1 $y1" >> $LOG
r=$(( (y1-y0)/2 )); adb shell input swipe $((x0+r)) $((y0+r)) $((x1-10)) $((y0+r)) 600; sleep 3
adb shell dumpsys activity services $P | grep -E "ServiceRecord|isForeground" | tee -a $LOG
# 測試軌跡：取自真實資料中的一個國道固定點，由南北向 100 km/h 開過去
python3 - > /tmp/track.txt <<'PY'
import csv,math
R=[r for r in csv.DictReader(open('app/src/main/assets/cameras.csv')) if r['類型']=='FIXED' and r['地點']=='國道一號南向306.1公里']
c=R[0]; la,lo,h=float(c['緯度']),float(c['經度']),math.radians(float(c['行進方位']))
v=122/3.6
for i in range(-34,8):
    d=i*v; print(f"{lo+d*math.sin(h)/(111320*math.cos(math.radians(la))):.6f} {la+d*math.cos(h)/111320:.6f}")
PY
i=0; while read lon lat; do adb emu geo fix $lon $lat 10 10 65.9 >/dev/null; i=$((i+1)); sleep 0.85
  if [ $i = 4 ]; then shot 02-driving; fi
  if [ $i = 27 ]; then shot 03-overspeed; adb shell dumpsys media_session | grep -A28 "SpeedCam" | grep -E "active=|state=|metadata|description" | tee -a $LOG; adb shell input keyevent HOME; sleep 0.5; shot 04-island; adb shell am start -n $P/.MainActivity >/dev/null; fi
done < /tmp/track.txt
demo(){ read a b c d <<< "$(tap 設定)"; W=$(adb shell wm size | grep -oE '[0-9]+x' | head -1 | tr -d x)
  read a b c d <<< "$(tap tabs)"; adb shell input tap $(( (a+c*3)/4 )) $(( (b+d)/2 )); sleep 1
  read a b c d <<< "$(tap $1)"; [ -z "$a" ] && { adb shell input swipe 500 1800 500 900 300; sleep 1; read a b c d <<< "$(tap $1)"; }
  adb shell input tap $(( (a+c)/2 )) $(( (b+d)/2 )); sleep 1.6; shot $2; sleep 6; }
demo demoSection 05-section; demo demoBay 06-bay; demo demoExit 07-exit
read a b c d <<< "$(tap tabs)"; adb shell input tap $(( (a+c*3)/4 )) $(( (b+d)/2 )); sleep 1; shot 08-settings
adb shell input swipe 500 2000 500 400 400; sleep 1; shot 09-settings2; adb shell input swipe 500 2000 500 400 400; sleep 1; shot 10-settings3
# 走哪條：模擬通知存取已允許時的服務連線
adb shell cmd notification allow_listener $P/$P.NavListener; sleep 2
adb shell dumpsys notification | grep -m3 -i "NavListener" | tee -a $LOG
# 深色與橫式
adb shell cmd uimode night yes; adb shell am force-stop $P; adb shell am start -W -n $P/.MainActivity >/dev/null; sleep 3; shot 11-dark
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 3; demo demoFixed 12-land
# 小視窗
adb shell settings put system user_rotation 0; sleep 2; adb shell am start -n $P/.MainActivity >/dev/null; sleep 1
echo "--- crash" >> $LOG; adb logcat -d -b crash | tail -60 >> $LOG; adb logcat -d | grep -E "AndroidRuntime|FATAL" | tail -30 >> $LOG
echo "crash lines: $(adb logcat -d -b crash | wc -l)" | tee -a $LOG
exit 0
