#!/bin/bash
# 在模擬器安裝 App，餵入國1南向的行車軌跡，檢查服務、告警、懸浮膠囊與媒體卡片
exec </dev/null
P=tw.tcri.speedcam; O=docs/screenshots; mkdir -p $O; LOG=$O/test.log; : > $LOG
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
find_tap(){ for k in 1 2 3 4 5 6 7 8 9 10; do tap "$1" && return 0; adb shell input swipe 500 900 500 300 300; sleep 1; done; say "找不到 $1"; return 1; }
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
adb shell settings put global hide_error_dialogs 1   # 模擬器桌面偶爾當掉，別讓視窗擋住測試
adb install -r app/build/outputs/apk/debug/app-debug.apk | tee -a $LOG
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION ACCESS_BACKGROUND_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; done
adb shell appops set $P SYSTEM_ALERT_WINDOW allow; adb shell settings put secure location_mode 3; adb logcat -c
calm(){ for k in 1 2 3 4; do tap "Close app|Wait" || return 0; echo "關掉模擬器的沒回應視窗" | tee -a $LOG; sleep 3; done; }
adb shell input keyevent HOME; sleep 8; calm                  # 模擬器剛開機時桌面常當掉，先處理掉
adb shell am start -W -n $P/.MainActivity >> $LOG; sleep 4; calm; shot 01-home

say "滑動啟動"
fg(){ adb shell dumpsys activity services $P | grep -c "isForeground=true"; }
for k in 1 2 3; do
  read a b c d <<< "$(box slide)"; echo "第 $k 次滑動，位置 $a $b $c $d" | tee -a $LOG
  [ -z "$a" ] && { sleep 3; continue; }
  r=$(( (d-b)/2 )); adb shell input swipe $((a+r)) $((b+r)) $((c-10)) $((b+r)) 600; sleep 3
  [ "$(fg)" -gt 0 ] && { echo "已啟動" | tee -a $LOG; break; }
  adb logcat -d | grep -E "InputDispatcher|tw.tcri.speedcam|ForegroundService" | tail -8 | cut -c1-220 | tee -a $LOG
done

say "行車：以 122 km/h 接近國1南向306.1公里（限110）"
feed -26 8 & F=$!
sleep 6; shot 02-driving; sleep 9.5; shot 03-overspeed
adb shell dumpsys location | grep -m2 -i "last location" | cut -c1-200 >> $LOG
wait $F; alerts | tee -a $LOG; adb logcat -d -s SpeedCam:* | grep -o "靠近提示音.*" | tee -a $LOG

say "回桌面：懸浮膠囊與媒體卡片"
adb logcat -c; adb shell input keyevent HOME; sleep 3; calm; feed -26 4 & F=$!
sleep 17; shot 04-island; adb shell dumpsys media_session | grep -A14 "SpeedCam" | grep -E "active=|state=|description" | cut -c1-180 | tee -a $LOG
wait $F; alerts | tee -a $LOG

say "懸浮膠囊：點一下展開，再按關閉"
adb logcat -b events -c; feed -26 4 & F=$!
sleep 4; adb shell input tap 110 446; sleep 1; shot 05-island-menu; adb shell input tap 533 446; sleep 1; shot 05-island-closed
echo "膠囊開關設定：$(adb shell run-as $P cat shared_prefs/speedcam.xml | grep -o 'island" value="[a-z]*')" | tee -a $LOG
wait $F; echo "行車 30 秒內通知更新次數：$(adb logcat -b events -d | grep notification_enqueue | grep -c $P)" | tee -a $LOG

say "從車機停止與啟動（App 在背景）"
adb shell am force-stop com.google.android.apps.maps; adb shell input keyevent HOME; sleep 1
adb shell cmd media_session dispatch pause; sleep 2; echo "停止後前景服務數: $(adb shell dumpsys activity services $P | grep -c isForeground=true)" | tee -a $LOG
adb shell cmd media_session dispatch play; sleep 3; adb shell dumpsys activity services $P | grep -E "isForeground" | cut -c1-60 | tee -a $LOG

say "示範畫面"
demo(){ adb shell am start -n $P/.MainActivity >/dev/null; sleep 1; tab 1; find_tap $1; sleep 1.6; shot $2; sleep 6; }
demo demoFixed 06-fixed; sleep 1; shot 06-fixed-near; sleep 7; adb logcat -d -s SpeedCam:* | grep -o "靠近提示音.*" | tail -1 | tee -a $LOG; demo demoSection 07-section; demo demoBay 08-bay; demo demoExit 09-exit; demo demoPass 16-passed
tab 1; shot 10-settings
read a b c d <<< "$(box segCard)"; adb shell input tap $((c-(c-a)/10)) $(((b+d)/2)); sleep 1; for k in "segCardIdle 5" "segCardCam 3"; do set -- $k; read a b c d <<< "$(box $1)"; adb shell input tap $((a+(c-a)*$2/8)) $(((b+d)/2)); sleep .5; done; sleep 1; shot 21-mix
read a b c d <<< "$(box segCard)"; adb shell input tap $((a+(c-a)/10)) $(((b+d)/2)); sleep 1

tab 1; find_tap demoRoad; sleep 2.5; shot 17-road-demo; sleep 3; shot 17-road-demo2; sleep 4; adb logcat -d -s SpeedCam:* | grep -o "分岔圖資.*" | tail -1 | tee -a $LOG
say "交流道圖：沒開 Google 導航時，國2 開過大湳不可以出現"
adb shell am force-stop $P; adb shell "run-as $P sed -i 's#</map>#<boolean name=\"roadPicture\" value=\"true\" /></map>#' shared_prefs/speedcam.xml"
adb shell am start -n $P/.MainActivity >/dev/null; sleep 3; tab 1; find_tap rowRoadNote; sleep 1; shot 18-road-setting; adb shell input swipe 540 700 540 1900 200; adb shell input swipe 540 700 540 1900 200; adb shell input swipe 540 700 540 1900 200; tab 0
adb logcat -c; read a b <<< "$(python3 -c "print(*open('tools/track_danan.txt').readline().split()[:2])")"; adb emu geo fix $a $b 10 10 48 >/dev/null
for k in 1 2 3; do read a b c d <<< "$(box slide)"; r=$(( (d-b)/2 )); adb shell input swipe $((a+r)) $((b+r)) $((c-10)) $((b+r)) 600; sleep 2; [ "$(fg)" -gt 0 ] && break; done
python3 - <<'PY' & F=$!
import subprocess,time
for l in open('tools/track_danan.txt'):
    a,b,v=l.split(); subprocess.run(['adb','emu','geo','fix',a,b,'10','10',f'{float(v)/1.852:.1f}'],stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL); time.sleep(.93)
PY
wait $F
echo "出現 $(adb logcat -d -s SpeedCam:* | grep -c "道路圖.*→") 次" | tee -a $LOG
adb shell am force-stop $P; [ "$NAV" = true ] || adb shell "run-as $P sed -i 's#<boolean name=\"roadPicture\" value=\"true\" />##' shared_prefs/speedcam.xml"

say "深色、橫式"
adb shell cmd uimode night yes; sleep 3; demo demoFork 11-dark
adb shell settings put system accelerometer_rotation 0; adb shell settings put system user_rotation 1; sleep 3; demo demoFixed 12-land
adb shell settings put system user_rotation 0; adb shell cmd uimode night no; sleep 2

if [ "$NAV" = true ]; then
say "走哪條：以 Google 地圖實際導航國1南向 → 台南"
adb shell am start -n $P/.MainActivity >/dev/null; sleep 4; adb shell input keyevent HOME
adb shell appops set $P SYSTEM_ALERT_WINDOW ignore
adb shell cmd notification allow_listener $P/$P.NavListener
adb shell cmd locale set-app-locales com.google.android.apps.maps --locales zh-TW
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant com.google.android.apps.maps android.permission.$g 2>/dev/null; done
python3 - > /tmp/freeway.txt <<'PY'
import sys; sys.path.insert(0,'tools'); from build_cameras import *
rows=list(csv.DictReader(open('data/raw/npa_7320.csv',encoding='utf-8-sig')))[1:]; fw=defaultdict(list)
for r in rows:
    if r['CityName']=='國道一號' and '高架' not in r['Address'] and km_of(r['Address']): fw[('1',False)].append((km_of(r['Address']),(float(r['Latitude']),float(r['Longitude']))))
fw[('1',False)].sort(); F=FreewayKm(fw); k=311.0
while k<323.0:
    h=F.at('1',k,True)
    if h: print(f"{h[0][1]:.6f} {h[0][0]:.6f}")
    k+=0.035
# 最後一段沿著 324 大灣出口的線形開，再走出口匝道
v=next(l for l in open('app/src/main/assets/forks.txt',encoding='utf-8') if l.startswith('2300492,12024806,181')).rstrip('\n').split('\t')
def pts(s):
    y=x=0; o=[]
    for i,p in enumerate(s.split(' ')):
        a,b=map(int,p.split(',')); y,x=(a,b) if i==0 else (y+a,x+b); o.append((y/1e5,x/1e5))
    return o
p=pts(v[4])+pts(v[6].split(';')[4])[1:]; left=0.0
import math
for (a,b),(c,d) in zip(p,p[1:]):
    n=math.hypot((c-a)*111320,(d-b)*102500)
    while left<n:
        t=left/n; print(f"{b+(d-b)*t:.6f} {a+(c-a)*t:.6f}"); left+=32
    left-=n
PY
echo "軌跡點數 $(wc -l < /tmp/freeway.txt)" | tee -a $LOG
python3 - <<'PY' & F=$!
import subprocess,time
L=[l.split() for l in open('/tmp/freeway.txt')]; t=time.time()
def fix(p): subprocess.run(['adb','emu','geo','fix',p[0],p[1],'10','10','62'],stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL)
for _ in range(45): fix(L[0]); time.sleep(1)
t=time.time()
for p in L: fix(p); t+=1; time.sleep(max(0,t-time.time()))
PY
adb logcat -c; adb shell am start -a android.intent.action.VIEW -d "google.navigation:q=22.9971,120.2127" com.google.android.apps.maps >/dev/null 2>&1; sleep 10
for k in 1 2 3 4 5; do tap "略過|我知道了|知道了|確定|開始|接受並繼續|不用了，謝謝|關閉" && sleep 4; done; sleep 6; shot 13-maps
echo "導航中、App 還沒啟動：前景服務 $(fg)，紀錄 $(adb shell run-as $P cat files/nav_log.txt 2>/dev/null | wc -l) 行，出聲 $(alerts | wc -l) 次" | tee -a $LOG
adb shell am start -n $P/.MainActivity --ez start true >/dev/null; sleep 4; shot 13-nav-start; adb shell input keyevent HOME
for k in 1 2 3 4 5 6 7 8 9; do sleep 20; case $k in 3|6|9) adb shell am start -n $P/.MainActivity >/dev/null; sleep 2; shot 14-nav-$k; adb shell input keyevent HOME;; esac; done
for k in $(seq 1 260); do sleep 1; adb logcat -d -s SpeedCam:* | grep -q "道路圖.*→" && break; done
adb shell am start -n $P/.MainActivity >/dev/null; sleep 3; shot 19-road-drive; adb shell input keyevent HOME; sleep 45
echo "交流道圖：$(adb logcat -d -s SpeedCam:* | grep -o "道路圖.*" | tr '\n' ';')" | tee -a $LOG
adb shell "run-as $P sed -i 's#<boolean name=\"roadPicture\" value=\"true\" />##' shared_prefs/speedcam.xml"
adb shell dumpsys notification --noredact | grep -A60 "pkg=com.google.android.apps.maps" | grep -E "category|flags=|android\.(title|text|subText|bigText|template|largeIcon)|channel=" | cut -c1-200 | sed -n 1,24p | tee -a $LOG
adb shell run-as $P cat files/nav_log.txt 2>/dev/null | tee -a $LOG
alerts | tee -a $LOG
kill $F 2>/dev/null
fi

say "接上車機自動啟動、拔線自動關閉（假的車機訊號，App 在背景）"
gradle assembleDebugAndroidTest --no-daemon -q 2>&1 | grep -E "e: |error|FAILED" | cut -c1-300 | tee -a $LOG
adb install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk >> $LOG
car(){ adb shell content call --uri content://androidx.car.app.connection --method set --arg $1 | cut -c1-80 >> $LOG; adb shell am broadcast -a androidx.car.app.connection.action.CAR_CONNECTION_UPDATED >/dev/null; }
adb shell cmd notification allow_listener $P/$P.NavListener
for ov in ignore allow; do
  adb shell appops set $P SYSTEM_ALERT_WINDOW $ov; adb shell am force-stop $P; car 0
  adb shell am start -n $P/.MainActivity >/dev/null; sleep 4; adb shell input keyevent HOME; sleep 8; adb logcat -c
  a=$(fg); car 2; sleep 5; b=$(fg); adb logcat -d -s SpeedCam:* | cut -c1-200 | tail -5 >> $LOG
  car 0; sleep 6; c=$(fg); sleep 10; d=$(fg)
  echo "懸浮權限 $ov：接上前 $a、接上後 $b、拔線 6 秒 $c、拔線 16 秒 $d、最近使用清單剩 $(adb shell dumpsys activity recents | grep -c "Recent #.*$P")" | tee -a $LOG
done

say "天氣"
adb logcat -d -s SpeedCam:* | grep -o "天氣.*" | tail -2 | tee -a $LOG
say "閃退紀錄"
adb logcat -d -b crash | grep -A12 "$P" | tee -a $LOG
echo "本 App 閃退次數: $(adb logcat -d -b crash | grep -c "Process: $P")" | tee -a $LOG
say "車機介面測試（同時餵 GPS）"
adb shell am force-stop com.google.android.apps.maps      # Google 導航講話時音樂本來就不會恢復，先關掉才量得準
adb shell am force-stop $P; adb logcat -c
feed -26 90 & F=$!
adb shell am instrument -w $P.test/androidx.test.runner.AndroidJUnitRunner | grep -vE "^\s+at (org\.junit|java|android|androidx)" | cut -c1-300 | tee -a $LOG
kill $F 2>/dev/null
adb logcat -d -s SpeedCam:I | grep -oE "(暫停中顯示|音樂暫停|音樂變小聲|靠近 11 秒|通過後 |卡片文字|天氣).*" | tee -a $LOG
echo "音樂暫停期間誰佔用聲音：" | tee -a $LOG
adb logcat -d -v time -s MediaFocusControl:I SpeedCam:I | grep -E "音樂暫停|AudioFocus" | grep -A40 -m1 "USAGE_MEDIA" | sed -E 's/^[0-9-]+ //; s/clientId=[^ ]*//; s/ +/ /g' | cut -c1-210 | tee -a $LOG
mkdir -p /tmp/cards; for f in $(adb shell run-as $P ls files/cards | tr -d '\r'); do adb exec-out run-as $P cat "files/cards/$f" > "/tmp/cards/$f"; done
mkdir -p /tmp/styles; for f in $(adb shell run-as $P ls files/styles | tr -d '\r'); do adb exec-out run-as $P cat "files/styles/$f" > "/tmp/styles/$f"; done
convert /tmp/styles/*.png -bordercolor '#111' -border 6 miff:- | montage - -tile 10x3 -geometry +3+3 -background '#111' $O/20-car-styles.png
convert /tmp/cards/*.png -background '#111' -bordercolor '#111' -border 8 miff:- | montage - -tile 5x3 -geometry +4+4 -background '#111' $O/15-car-cards.png
exit 0
