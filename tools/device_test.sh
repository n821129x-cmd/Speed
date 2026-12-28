#!/bin/bash
# 在模擬器安裝 App，餵入國1南向的行車軌跡，檢查服務、告警、小視窗與媒體卡片
exec </dev/null
P=tw.tcri.speedcam; O=docs/screenshots; rm -rf $O; mkdir -p $O; LOG=$O/test.log; : > $LOG
which convert >/dev/null || sudo apt-get install -qq -y imagemagick >/dev/null
say(){ echo "== $*" | tee -a $LOG; }
shot(){ adb exec-out screencap -p > /tmp/s.png; convert /tmp/s.png -resize 540x $O/$1.png; }
box(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1
  python3 - "$1" <<'PY'
import re,sys
s=open('/tmp/u.xml',encoding='utf-8').read()
for m in re.finditer(r'<node [^>]*>',s):
    n=m.group(0)
    if re.search(r'text="(%s)"'%sys.argv[1],n) or f'resource-id="tw.tcri.speedcam:id/{sys.argv[1]}"' in n:
        print(*re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1))); break
PY
}
tap(){ read a b c d <<< "$(box "$1")"; [ -z "$a" ] && return 1; adb shell input tap $(( (a+c)/2 )) $(( (b+d)/2 )); }
tab(){ read a b c d <<< "$(box tabs)"; adb shell input tap $(( $1==0 ? (a*3+c)/4 : (a+c*3)/4 )) $(( (b+d)/2 )); sleep 1; }
find_tap(){ for k in 1 2 3 4; do tap "$1" && return 0; adb shell input swipe 500 1500 500 800 300; sleep 1; done; say "找不到 $1"; return 1; }
alerts(){ adb logcat -d -s SpeedCam:I | grep -o "ALERT.*"; }
feed(){ # 每秒一點：$1 起點秒 $2 終點秒（0 = 到達測速點）
python3 - $1 $2 <<'PY'
import csv,math,subprocess,sys,time
c=next(r for r in csv.DictReader(open('app/src/main/assets/cameras.csv')) if r['地點']=='國道一號南向306.1公里')
la,lo,h=float(c['緯度']),float(c['經度']),math.radians(float(c['行進方位'])); v=122/3.6; t=time.time()
for i in range(int(sys.argv[1]),int(sys.argv[2])):
    d=i*v; x=lo+d*math.sin(h)/(111320*math.cos(math.radians(la))); y=la+d*math.cos(h)/111320
    subprocess.run(['adb','emu','geo','fix',f'{x:.6f}',f'{y:.6f}','10','10','65.9'],stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL)
    t+=1; time.sleep(max(0,t-time.time()))
PY
}
adb install -r app/build/outputs/apk/debug/app-debug.apk | tee -a $LOG
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; done
adb shell appops set $P SYSTEM_ALERT_WINDOW allow; adb shell settings put secure location_mode 3; adb logcat -c
adb shell am start -W -n $P/.MainActivity >> $LOG; sleep 4; shot 01-home

say "滑動啟動"
read a b c d <<< "$(box slide)"; r=$(( (d-b)/2 )); adb shell input swipe $((a+r)) $((b+r)) $((c-10)) $((b+r)) 600; sleep 3
adb shell dumpsys activity services $P | grep -E "isForeground" | cut -c1-60 | tee -a $LOG

say "行車：以 122 km/h 接近國1南向306.1公里（限110）"
feed -26 8 & F=$!
sleep 6; shot 02-driving; sleep 9.5; shot 03-overspeed
adb shell dumpsys location | grep -m2 -i "last location" | cut -c1-200 >> $LOG
wait $F; alerts | tee -a $LOG

say "回桌面：懸浮膠囊與媒體卡片"
adb logcat -c; adb shell input keyevent HOME; feed -26 4 & F=$!
sleep 17; shot 04-island; adb shell dumpsys media_session | grep -A14 "SpeedCam" | grep -E "active=|state=|description" | cut -c1-180 | tee -a $LOG
wait $F; alerts | tee -a $LOG

say "小視窗"
adb shell am start -n $P/.MainActivity >/dev/null; sleep 2; tab 1; find_tap rowPip; sleep 4
feed -26 4 & F=$!; sleep 17; shot 05-pip; wait $F
adb shell dumpsys activity activities | grep -m2 -E "mWindowingMode=pinned|windowingMode=pinned" | cut -c1-120 | tee -a $LOG

say "從車機停止與啟動（App 在背景）"
adb shell am force-stop com.google.android.apps.maps; adb shell input keyevent HOME; sleep 1
adb shell cmd media_session dispatch pause; sleep 2; echo "停止後服務數: $(adb shell dumpsys activity services $P | grep -c SpeedService)" | tee -a $LOG
adb shell cmd media_session dispatch play; sleep 3; adb shell dumpsys activity services $P | grep -E "isForeground" | cut -c1-60 | tee -a $LOG

say "示範畫面"
demo(){ adb shell am start -n $P/.MainActivity >/dev/null; sleep 1; tab 1; find_tap $1; sleep 1.6; shot $2; sleep 6; }
demo demoFixed 06-fixed; demo demoSection 07-section; demo demoBay 08-bay; demo demoExit 09-exit
tab 1; shot 10-settings

say "深色、橫式"
adb shell cmd uimode night yes; sleep 3; demo demoFork 11-dark
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 3; demo demoFixed 12-land
adb shell settings put system user_rotation 0; adb shell cmd uimode night no; sleep 2

say "走哪條：嘗試以 Google 地圖實際導航"
adb shell cmd notification allow_listener $P/$P.NavListener
adb shell pm list packages | grep -E "apps.maps" | tee -a $LOG
adb shell cmd locale set-app-locales com.google.android.apps.maps --locales zh-TW 2>/dev/null
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant com.google.android.apps.maps android.permission.$g 2>/dev/null; done
feed -26 120 & F=$!
adb shell am start -a android.intent.action.VIEW -d "google.navigation:q=22.9977,120.2127" com.google.android.apps.maps >/dev/null 2>&1; sleep 12; shot 13-maps
for k in 1 2 3 4 5; do tap "略過|跳過|確定|我知道了|知道了|開始|接受並繼續|SKIP|Skip|OK|Got it|GOT IT|Start|Accept &amp; continue|不用了，謝謝" && sleep 3; done; sleep 8; shot 14-maps
adb shell run-as $P cat files/nav_log.txt 2>/dev/null | tail -20 | tee -a $LOG
kill $F 2>/dev/null

say "閃退紀錄"
adb logcat -d -b crash | grep -A12 "$P" | tee -a $LOG
echo "本 App 閃退次數: $(adb logcat -d -b crash | grep -c "Process: $P")" | tee -a $LOG
exit 0
