#!/usr/bin/env python3
"""
下載官方原始資料到 data/raw/。
  python3 tools/fetch_data.py         只抓警政署測速點（每週排程用）
  python3 tools/fetch_data.py --links 匝道目的地與出口編號
  python3 tools/fetch_data.py --all   連同省道里程與 OpenStreetMap 一起更新
單一來源失敗時保留舊檔；警政署抓不到則以失敗結束。
"""
import os, ssl, sys, time, urllib.parse, urllib.request

RAW = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "data", "raw")
UA = {"User-Agent": "SpeedCam-data-build/2.0 (+https://github.com/n821129x-cmd/Speed)", "Accept": "*/*"}

# 警政署「測速執法設置點」 https://data.gov.tw/dataset/7320 （每日更新，含國道與區間測速）
NPA = ("https://opdadm.moi.gov.tw/api/v1/no-auth/resource/api/dataset/"
       "EA5E6FCD-B82D-43B7-A5CF-E9893253187E/resource/7619119A-BA1B-4BF7-B6CB-69527C1D1F40/download")
# 公路局「省道里程坐標」 https://data.gov.tw/dataset/7040 （用來換算區間測速起訖點）
THB = "https://www.thb.gov.tw/Common/ThbOpenDataService.ashx?SN=484&format=4&rel=156905"
OVERPASS = ["https://overpass-api.de/api/interpreter", "https://overpass.private.coffee/api/interpreter",
            "https://overpass.kumi.systems/api/interpreter"]

# OpenStreetMap（ODbL）：避車彎、國道車道（方向與速限）、里程牌、區間測速隧道
BBOX = "21.8,118.1,26.5,122.2"
Q_BAYS = f"""[out:json][timeout:200];(node["highway"="emergency_bay"]({BBOX});way["highway"="emergency_bay"]({BBOX}););out tags center;"""
Q_ELEVATED = f"""[out:json][timeout:200];way["highway"~"^(motorway|trunk)$"]["bridge"]({BBOX});out tags geom;"""
Q_EXPRESS = f"""[out:json][timeout:200];way["highway"~"^(trunk|motorway)$"]["ref"~"(^|;)台?(61|62|64|65|66|68|72|74|76|78|82|84|86|88)(甲|乙)?(;|$)"]({BBOX});out tags geom;"""
Q_MISC = """[out:json][timeout:240];area["ISO3166-1"="TW"][admin_level=2]->.tw;
node["highway"="milestone"](area.tw);out;
way["tunnel"]["highway"]["name"~"自強隧道|辛亥隧道|瑪陵|東澳隧道|觀音隧道|谷風隧道|中仁隧道|仁水隧道|草埔"](area.tw);out geom;"""
Q_MOTORWAY = """[out:json][timeout:240];area["ISO3166-1"="TW"][admin_level=2]->.tw;
way["highway"="motorway"](area.tw);out geom;"""

# 匝道「通往哪裡」與出口編號（前方道路圖用）
Q_LINKS = """[out:json][timeout:240];area["ISO3166-1"="TW"][admin_level=2]->.tw;
(way["highway"~"^(motorway_link|trunk_link)$"](area.tw);
 node["highway"="motorway_junction"](area.tw););out tags geom;"""


def get(url, data=None, tries=3, relaxed=False, timeout=120):
    ctx = ssl.create_default_context()
    if relaxed:  # 部分政府憑證缺 Subject Key Identifier：只放寬該項嚴格檢查，仍驗證憑證鏈
        ctx.verify_flags &= ~ssl.VERIFY_X509_STRICT
    for n in range(tries):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, data=data, headers=UA), timeout=timeout, context=ctx) as r:
                return r.read()
        except Exception as e:
            print(f"  {url[:45]} 第 {n+1} 次失敗：{e}", file=sys.stderr)
            time.sleep(15 * (n + 1))
    return None


def save(name, blob, min_size):
    if not blob or len(blob) < min_size:
        print(f"✗ {name} 失敗，沿用舊檔")
        return False
    with open(os.path.join(RAW, name), "wb") as f:
        f.write(blob)
    print(f"✓ {name} {len(blob):,} bytes", flush=True)
    return True


def overpass(q):
    for u in OVERPASS:
        b = get(u, urllib.parse.urlencode({"data": q}).encode(), tries=2, timeout=260)
        if b and b.lstrip().startswith(b"{"):
            return b
    return None


if __name__ == "__main__":
    os.makedirs(RAW, exist_ok=True)
    ok = save("npa_7320.csv", get(NPA, relaxed=True), 50_000)
    if not ok:
        sys.exit("警政署資料下載失敗，保留原資料")
    if "--express" in sys.argv:
        sys.exit(0 if save("osm_express.json", overpass(Q_EXPRESS), 100_000) else "快速公路線形下載失敗")
    if "--links" in sys.argv:
        sys.exit(0 if save("osm_links.json", overpass(Q_LINKS), 100_000) else "匝道資料下載失敗")
    if "--all" not in sys.argv:
        sys.exit(0)
    save("thb_7040.csv", get(THB, relaxed=True), 100_000)
    save("osm_bays.json", overpass(Q_BAYS), 300)
    save("osm_elevated.json", overpass(Q_ELEVATED), 10_000)
    save("osm_express.json", overpass(Q_EXPRESS), 100_000)
    save("osm_misc.json", overpass(Q_MISC), 300)
    save("osm_motorway.json", overpass(Q_MOTORWAY), 10_000)
    save("osm_links.json", overpass(Q_LINKS), 100_000)
