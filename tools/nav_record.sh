#!/bin/bash
# 用 Google 地圖實際導航一段路，錄下通知原文與 GPS 軌跡，供單元測試重播
# 用法：nav_record.sh 名稱 起點lon,lat 終點lon,lat [途經lon,lat]
exec </dev/null
N=$1; A=$2; B=$3; V=$4; P=tw.tcri.speedcam; G=com.google.android.apps.maps; O=app/src/test/resources/nav; mkdir -p $O
curl -fsS --retry 3 -o /tmp/route.json "https://router.project-osrm.org/route/v1/driving/$A;${V:+$V;}$B?overview=full&geometries=geojson&annotations=speed&continue_straight=true" || exit 1
python3 - <<'PY'
import json,math
r=json.load(open('/tmp/route.json'))['routes'][0]; c=r['geometry']['coordinates']; sp=[s for l in r['legs'] for s in l['annotation']['speed']]
print('路線公尺',r['distance'],'點',len(c),'速度',len(sp))
out=[]; t=0.0; nxt=0.0
for i,(p,q) in enumerate(zip(c,c[1:])):
    L=math.hypot((q[0]-p[0])*101800,(q[1]-p[1])*111320); v=min(28.0,max(9.0,sp[min(i,len(sp)-1)]*1.15)); T=L/v
    while nxt<=t+T and T>0:
        k=(nxt-t)/T; out.append(f"{p[0]+(q[0]-p[0])*k:.6f} {p[1]+(q[1]-p[1])*k:.6f} {v*3.6:.0f}"); nxt+=1
    t+=T
open('/tmp/track.txt','w').write('\n'.join(out)); print('秒數',len(out))
PY
adb shell settings put global hide_error_dialogs 1
adb install -r app/build/outputs/apk/debug/app-debug.apk
for g in ACCESS_FINE_LOCATION ACCESS_COARSE_LOCATION POST_NOTIFICATIONS; do adb shell pm grant $P android.permission.$g; adb shell pm grant $G android.permission.$g 2>/dev/null; done
adb shell settings put secure location_mode 3
adb shell cmd notification allow_listener $P/$P.NavListener
adb shell cmd locale set-app-locales $G --locales zh-TW
adb shell run-as $P mkdir -p files/icons
adb shell am start -W -n $P/.MainActivity --ez start true >/dev/null; sleep 3      # 開始提醒後才會記錄
python3 - $N <<'PY' & F=$!
import subprocess,sys,time
L=[l.split() for l in open('/tmp/track.txt')]
def fix(p,v): subprocess.run(['adb','emu','geo','fix',p[0],p[1],'10','10',f'{v/1.852:.1f}'],stdout=subprocess.DEVNULL,stdin=subprocess.DEVNULL)
off=float(subprocess.run(['adb','shell','date +%s.%N'],capture_output=True,text=True,stdin=subprocess.DEVNULL).stdout)-time.time()
for _ in range(60): fix(L[0],0); time.sleep(1)
o=open(f'app/src/test/resources/nav/{sys.argv[1]}.track.txt','w'); t=time.time()
for p in L:
    fix(p,float(p[2])); o.write(f"{int(time.time()+off)} {p[1]} {p[0]} {p[2]}\n"); o.flush(); t+=1; time.sleep(max(0,t-time.time()))
PY
box(){ adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml /tmp/u.xml >/dev/null 2>&1; python3 - "$1" <<'PY'
import re,sys
for m in re.finditer(r'<node [^>]*>',open('/tmp/u.xml',encoding='utf-8').read()):
    n=m.group(0)
    if re.search(r'text="(%s)"'%sys.argv[1],n): print(*re.findall(r'\d+',re.search(r'bounds="([^"]*)"',n).group(1))); break
PY
}
sleep 5
adb shell am start -a android.intent.action.VIEW -d "google.navigation:q=${B#*,},${B%,*}" $G; sleep 10
for k in 1 2 3 4 5; do read a b c d <<< "$(box '略過|我知道了|知道了|確定|開始|接受並繼續|不用了，謝謝|關閉')"; [ -n "$a" ] && adb shell input tap $(( (a+c)/2 )) $(( (b+d)/2 )) && sleep 4; done
adb exec-out screencap -p > /tmp/$N.png
if [ "$PROBE" = true ]; then      # 查通知格式：印出 Google 地圖通知的所有欄位
  adb shell dumpsys package $G | grep -m1 versionName; adb shell getprop ro.build.version.release_or_codename
  for k in 1 2 3 4; do sleep 25; echo "== 第 $k 次"; adb shell dumpsys notification --noredact | awk '/NotificationRecord\(/{on=/com.google.android.apps.maps/} on' | grep -vE "^ *(mImportance|mAdjust|mRanking|stats|mSound|mVibration|mLight|mShow|mInterrupt|mIntercept|mHidden|mCreation|mVisib|mUpdate|mGlobal|mPackage|mUser|mSnooze|record|opPkg)" | head -70; done
  adb shell "run-as $P cat files/nav_log.txt" | tail -25; adb exec-out screencap -p > /tmp/$N-2.png; kill $F; exit 0
fi
wait $F; sleep 3
adb shell "run-as $P cat files/nav_log.txt" | tr -d '\r' > $O/$N.nav.txt
echo "時區 $(adb shell date +%z)" >> $O/$N.nav.txt
wc -l $O/$N.*
# 每種下一步的箭頭圖，用文字畫在紀錄裡，查左右判斷用
mkdir -p /tmp/ic; adb exec-out run-as $P tar -C files -cf - icons | tar -C /tmp/ic -xf -
python3 - <<'PY'
import glob,os
try: from PIL import Image
except ImportError: os.system('pip install -q pillow --break-system-packages'); from PIL import Image
t=[l.rstrip('\n').split(' ',1) for l in open('/tmp/ic/icons/list.txt',encoding='utf-8')]; seen=set()
for f in sorted(glob.glob('/tmp/ic/icons/*.png')):
    k=int(os.path.basename(f)[:-4]); txt=min(t,key=lambda x:abs(int(x[0])-k))[1]; road=txt.split('｜',1)[-1]
    im=Image.open(f).convert('RGBA'); a=im.resize((32,32)); key=(road,a.tobytes())
    if key in seen: continue
    seen.add(key); print('圖示',txt)
    for y in range(32): print('圖| '+''.join(' ' if p[3]<60 else '.' if p[3]<170 else '#' for p in (a.getpixel((x,y)) for x in range(32))))
PY
exit 0
