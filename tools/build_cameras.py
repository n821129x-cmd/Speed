#!/usr/bin/env python3
"""
把 data/raw/ 的官方資料整理成 App 用的 app/src/main/assets/cameras.csv

類型
  FIXED    固定式測速（警政署 7320）
  SECTION  區間平均速率，一個方向一列，含終點座標與長度
  BAY      國道避車彎（OpenStreetMap），可能有臨時測速

重點處理
  * 「往南」只是名目方向，道路實際走向可能差 90 度（例：國1內湖段），
    因此用里程牌與國道線形換算每一點的實際行進方位。
  * 區間測速原始資料只有一個座標，用文字中的里程換算起點與終點。
"""
import csv, io, json, math, os, re, sys
from collections import defaultdict

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RAW = os.path.join(ROOT, "data", "raw")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "cameras.csv")
FIELDS = ["編號", "類型", "地點", "緯度", "經度", "速限", "行進方位", "方向容差", "終點緯度", "終點經度", "區間長度", "來源"]

TOL_ROAD, TOL_NOMINAL = 65, 80     # 換算過線形 / 只有名目方向


# ---------------------------------------------------------------- 幾何
def dist(a, b):
    p1, p2 = math.radians(a[0]), math.radians(b[0])
    h = math.sin((p2 - p1) / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(math.radians(b[1] - a[1]) / 2) ** 2
    return 12742000 * math.asin(min(1, math.sqrt(h)))


def bearing(a, b):
    p1, p2, dl = math.radians(a[0]), math.radians(b[0]), math.radians(b[1] - a[1])
    return math.degrees(math.atan2(math.sin(dl) * math.cos(p2),
                                   math.cos(p1) * math.sin(p2) - math.sin(p1) * math.cos(p2) * math.cos(dl))) % 360


def adiff(a, b):
    d = abs(a - b) % 360
    return 360 - d if d > 180 else d


def seg_dist(p, a, b):
    k = math.cos(math.radians(p[0]))
    ax, ay = (a[1] - p[1]) * k * 111320, (a[0] - p[0]) * 111320
    bx, by = (b[1] - p[1]) * k * 111320, (b[0] - p[0]) * 111320
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    t = 0 if L == 0 else max(0, min(1, -(ax * dx + ay * dy) / L))
    return math.hypot(ax + t * dx, ay + t * dy)


# ---------------------------------------------------------------- 方向文字
CARD = {"北": 0, "東北": 45, "東": 90, "東南": 135, "南": 180, "西南": 225, "西": 270, "西北": 315}
C = "(東北|東南|西南|西北|東|西|南|北)"


def nominal(s):
    """回傳名目行進方位；雙向或看不懂（往某地）回傳 None"""
    s = re.sub(r"[(（].*?[)）]", "", s or "").strip()
    if "雙向" in s:
        return None
    m = re.fullmatch(C + "[向往至]" + C + "向?", s)
    if m:
        return CARD[m.group(2)]
    m = re.search(r"往" + C + r"(方向|向)?$", s) or re.fullmatch(C + r"向(車道|方向)?", s)
    if m:
        return CARD[m.group(1)]
    if re.search(r"南下(車道|方向)?$", s):
        return 180
    if re.search(r"北上(車道|方向)?$", s):
        return 0
    return None


# ---------------------------------------------------------------- 省道里程
def norm_road(s):
    return s.replace("臺", "台")


NUM = {"一": "1", "二": "2", "三": "3", "四": "4", "五": "5", "六": "6", "七": "7", "八": "8", "九": "9", "十": "10"}


def road_of(addr):
    a = norm_road(addr)
    a = re.sub(r"台([一二三四五六七八九十])(甲|乙|丙|丁|戊|己|庚|辛)?線", lambda m: "台" + NUM[m.group(1)] + (m.group(2) or "") + "線", a)
    m = re.search(r"台(\d+)(甲|乙|丙|丁|戊|己|庚|辛)?線?", a)
    return "台" + m.group(1) + (m.group(2) or "") if m else None


KM = re.compile(r"(\d+(?:\.\d+)?)\s*(?:[Kk]|公里)(?:\s*\+?\s*(\d{1,3})\s*[mｍM]?)?")


def km_of(addr):
    m = KM.search(addr)
    return float(m.group(1)) + (int(m.group(2)) / 1000 if m.group(2) else 0) if m else None


def km_pairs(addr):
    a = addr.replace("主線", "")
    num = r"(\d+(?:\.\d+)?)\s*(?:[Kk]|公里)?\s*(?:\+\s*(\d{1,3})\s*[mｍM]?)?"
    out = []
    # 「台9線110k+960m至蘇澳鎮台9線108k+224m」中間可能夾地名
    for m in re.finditer(num + r"\s*(?:處)?\s*(?:至|~|-)\s*(?:[^\d,;；/]{0,4}台\d+線)?" + num + r"\s*(?:[Kk]|公里|[mｍ]|\()", norm_road(a)):
        v = [float(m.group(1)) + int(m.group(2) or 0) / 1000, float(m.group(3)) + int(m.group(4) or 0) / 1000]
        if 0.2 < abs(v[0] - v[1]) < 30:
            out.append(tuple(v))
    return out


class Stakes:
    """里程牌：公路編號 -> 依里程排序的座標"""

    def __init__(self):
        acc = defaultdict(lambda: defaultdict(list))
        text = open(os.path.join(RAW, "thb_7040.csv"), "rb").read().decode("cp950", "replace")
        for r in csv.DictReader(io.StringIO(text)):
            m = re.match(r"(\d+)K\+(\d+)", r["起點樁號"] or "")
            try:
                p = (float(r["坐標-N-WGS84"]), float(r["坐標-E-WGS84"]))
            except (TypeError, ValueError):
                continue
            if m and 21 < p[0] < 26.6 and 118 < p[1] < 123:
                acc[norm_road(r["公路編號"]).replace("線", "")][round(int(m.group(1)) + int(m.group(2)) / 1000, 1)].append(p)
        self.r = {}
        for road, ks in acc.items():
            pts = []
            for k in sorted(ks):
                v = sorted(ks[k])
                pts.append((k, v[len(v) // 2]))     # 取中位點，避開個別錯誤
            self.r[road] = pts

    def at(self, road, km, near=None):
        pts = self.r.get(road)
        if not pts or km is None:
            return None
        lo = [p for p in pts if p[0] <= km + 1e-6]
        hi = [p for p in pts if p[0] >= km - 1e-6]
        if not lo or not hi:
            e = lo[-1] if lo else hi[0]
            return e[1] if abs(e[0] - km) <= 0.6 else None
        a, b = lo[-1], hi[0]
        if b[0] - a[0] < 1e-6:
            return a[1]
        if b[0] - a[0] > 3:
            return None
        t = (km - a[0]) / (b[0] - a[0])
        return (a[1][0] + (b[1][0] - a[1][0]) * t, a[1][1] + (b[1][1] - a[1][1]) * t)

    def tangent(self, road, km, w=0.25):
        """里程增加方向的方位"""
        for ww in (w, 0.6, 1.2):
            a, b = self.at(road, km - ww), self.at(road, km + ww)
            if a is None: a, bb = self.at(road, km), b
            else: bb = b or self.at(road, km)
            if a and bb and dist(a, bb) > 100:
                return bearing(a, bb)
        return None


# ---------------------------------------------------------------- 國道線形
class Motorway:
    def __init__(self):
        self.grid = defaultdict(list)
        els = json.load(open(os.path.join(RAW, "osm_motorway.json"), encoding="utf-8"))["elements"]
        for w in els:
            t, g = w["tags"], [(p["lat"], p["lon"]) for p in w.get("geometry", [])]
            lim = re.match(r"\d+", t.get("maxspeed", ""))
            for a, b in zip(g, g[1:]):
                if t.get("oneway") == "-1":
                    a, b = b, a
                s = (a, b, t.get("ref", ""), int(lim.group()) if lim else None)
                n = max(1, int(dist(a, b) // 400) + 1)
                for i in range(n + 1):
                    c = (a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n)
                    self.grid[(round(c[0] * 200), round(c[1] * 200))].append(s)

    def near(self, p, radius):
        gy, gx = round(p[0] * 200), round(p[1] * 200)
        seen = {}
        for y in (-1, 0, 1):
            for x in (-1, 0, 1):
                for s in self.grid[(gy + y, gx + x)]:
                    d = seg_dist(p, s[0], s[1])
                    if d <= radius:
                        seen[(s[0], s[1])] = (d, s)
        return sorted(seen.values(), key=lambda v: v[0])


FWY = {"一": "1", "二": "2", "三": "3", "四": "4", "五": "5", "六": "6", "八": "8", "十": "10", "三甲": "3甲", "二甲": "2甲"}


def fwy_ref(name):
    m = re.search(r"國道([一二三四五六七八九十\d]+)號?(甲)?", name)
    if not m:
        return None
    n = m.group(1)
    return (n if n.isdigit() else FWY.get(n, "")) + (m.group(2) or "")


# ---------------------------------------------------------------- 主流程
def main():
    stakes, mw = Stakes(), Motorway()
    rows = list(csv.DictReader(open(os.path.join(RAW, "npa_7320.csv"), encoding="utf-8-sig")))[1:]
    out, notes = [], []
    st = defaultdict(int)

    # 國道：由同一條國道其他測速點的里程，推算「里程增加」的走向
    fw = defaultdict(list)
    for r in rows:
        ref = fwy_ref(r["CityName"]) if r["CityName"].startswith("國道") else None
        k = km_of(r["Address"])
        if ref and k is not None:
            fw[(ref, "高架" in r["Address"])].append((k, (float(r["Latitude"]), float(r["Longitude"]))))
    for v in fw.values():
        v.sort()

    def fwy_dir(ref, p, km, nom, elevated):
        inc = nom in (90, 135, 180)
        # 座標與里程對得起來的鄰點才採用（原始資料有少數座標標錯）
        v = [x for x in fw.get((ref, elevated), []) + fw.get((ref, not elevated), [])
             if km is not None and 0.8 < abs(x[0] - km) < 40
             and 0.45 * abs(x[0] - km) - 0.3 < dist(p, x[1]) / 1000 < 1.03 * abs(x[0] - km) + 0.3]
        v.sort()
        lo, hi = [x for x in v if x[0] < km][-1:], [x for x in v if x[0] > km][:1]
        a = lo[0][1] if lo else p
        b = hi[0][1] if hi else p
        guess = bearing(a, b) if dist(a, b) > 500 else None
        guess = nom if guess is None else (guess if inc else (guess + 180) % 360)
        if adiff(guess, nom) > 115:
            guess = nom
        cand = [(d, s) for d, s in mw.near(p, 120) if s[2].split(";")[0] == ref]
        cand = [(d + adiff(bearing(s[0], s[1]), guess) * 0.5, s) for d, s in cand if adiff(bearing(s[0], s[1]), guess) < 85]
        if not cand:
            return guess, TOL_NOMINAL
        return bearing(*min(cand, key=lambda c: c[0])[1][:2]), TOL_ROAD

    seen = set()
    for r in rows:
        p = (float(r["Latitude"]), float(r["Longitude"]))
        if not (21 < p[0] < 26.6 and 118 < p[1] < 123):
            notes.append(("座標異常，略過", r["Address"])); st["drop"] += 1
            continue
        addr = r["Address"].strip()
        city = r["CityName"].strip()
        name = addr if city.startswith("國道") or addr.startswith(city) else city + addr
        d, m = r["direct"].strip(), re.search(r"\d+", r["limit"])
        limit = int(m.group()) if m else ""
        nom = nominal(d)

        if "區間" in d or "區間" in addr:
            sections(r, p, name, limit, stakes, out, notes, st)
            continue

        # 兩方向速限不同，例如「南向50北向60」
        two = re.findall(C + r"向(\d{2,3})", d)
        items = [(CARD[c], int(v)) for c, v in two] if len(two) == 2 else [(nom, limit)]
        for nm, lim in items:
            b, tol = nm, TOL_NOMINAL
            if nm is not None:
                if city.startswith("國道"):
                    b, tol = fwy_dir(fwy_ref(city), p, km_of(addr), nm, "高架" in addr)
                    st["fwy_geom" if tol == TOL_ROAD else "fwy_guess"] += 1
                else:
                    road, km = road_of(addr), km_of(addr)
                    q = stakes.at(road, km) if road and km is not None else None
                    if q and dist(p, q) < 800:
                        t = stakes.tangent(road, km)
                        if t is not None:
                            inc, dec = adiff(t, nm), adiff((t + 180) % 360, nm)
                            if abs(inc - dec) > 40:
                                b, tol = (t if inc < dec else (t + 180) % 360), TOL_ROAD; st["prov_geom"] += 1
                            else:                   # 幾乎垂直：依「由北向南、由西向東」的編號慣例
                                b, tol = (t if nm in (90, 135, 180) else (t + 180) % 360), TOL_ROAD; st["prov_conv"] += 1
            key = (round(p[0], 5), round(p[1], 5), None if b is None else round(b / 45), lim)
            if key in seen:
                st["dup"] += 1
                continue
            seen.add(key)
            out.append(dict(kind="FIXED", name=name, p=p, limit=lim, b=b, tol=tol, src="警政署"))
            st["FIXED"] += 1

    bays(mw, out, st)

    n = defaultdict(int)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, "w", encoding="utf-8", newline="") as f:
        w = csv.writer(f, lineterminator="\n")
        w.writerow(FIELDS)
        for o in out:
            n[o["kind"]] += 1
            e = o.get("end")
            w.writerow([f"{o['kind'][0]}{n[o['kind']]:04d}", o["kind"], re.sub(r"\s+", " ", o["name"]), round(o["p"][0], 6), round(o["p"][1], 6),
                        o["limit"] or "", "" if o["b"] is None else round(o["b"]) % 360, "" if o["b"] is None else o["tol"],
                        round(e[0], 6) if e else "", round(e[1], 6) if e else "", round(o["len"]) if o.get("len") else "", o["src"]])
    print(dict(st)); print("輸出", dict(n), "->", os.path.relpath(OUT, ROOT))
    for a, b in notes:
        print("  ※", a, "｜", b)
    if n["FIXED"] < 1000 or n["SECTION"] < 40:
        sys.exit("筆數異常偏低，停止輸出")


# ---------------------------------------------------------------- 區間測速
# 文字沒有里程或非省道者，逐筆指定（起點, 終點, 長度 m）；座標取自警政署該筆與 OSM 隧道洞口
def tunnel(name, ref=None):
    """OSM 雙孔隧道 -> [(入口, 出口, 長度)]，依 oneway 方向"""
    res = []
    for w in json.load(open(os.path.join(RAW, "osm_misc.json"), encoding="utf-8"))["elements"]:
        t = w.get("tags", {})
        if w["type"] != "way" or t.get("name") != name or t.get("highway") not in ("primary", "secondary", "trunk"):
            continue
        if ref != t.get("ref"):
            continue
        g = [(q["lat"], q["lon"]) for q in w["geometry"]]
        L = sum(dist(a, b) for a, b in zip(g, g[1:]))
        res.append((g[0], g[-1], L, t.get("oneway") == "yes"))
    return res


def sections(r, p, name, limit, stakes, out, notes, st):
    addr, d = r["Address"], r["direct"]
    clean = re.sub(r"[(（](雙向|區間測速)[)）]|，雙向", "", name).replace("區間測速", "")

    def add(a, b, L, label=""):
        if min(dist(p, a), dist(p, b)) > L + 1500:
            notes.append(("區間換算離原始座標太遠，改為單點提醒", addr)); return False
        for o in out:                      # 同一方向重複
            if o["kind"] == "SECTION" and o.get("end") and dist(o["p"], a) < 150 and dist(o["end"], b) < 150:
                return True
        out.append(dict(kind="SECTION", name=clean + label, p=a, end=b, len=L, limit=limit, b=None, tol=TOL_ROAD, src="警政署"))
        out[-1]["b"] = start_b(a, b)
        st["SECTION"] += 1
        return True

    cur = {}

    def start_b(a, b):
        return cur.get((a, b), bearing(a, b))

    ok = False
    road, pairs = road_of(addr), km_pairs(addr)
    if road and pairs:
        both = "雙向" in d or "雙向" in addr
        inc = [q for q in pairs if q[0] < q[1]]
        dec = [q for q in pairs if q[0] > q[1]]
        if inc and dec:
            both = False                   # 兩方向各自列出
        jobs = pairs + ([(b, a) for a, b in pairs] if both else [])
        for ka, kb in jobs:
            a, b = stakes.at(road, ka), stakes.at(road, kb)
            if not a or not b:
                notes.append((f"里程牌查無 {road} {ka}~{kb}", addr)); continue
            t = stakes.tangent(road, ka)
            nm = nominal(d)
            if not both and not (inc and dec) and nm is not None and adiff(bearing(a, b), nm) > 90:
                a, b, ka, kb = b, a, kb, ka       # 文字里程順序與行車方向相反
                t = stakes.tangent(road, ka)
            if t is not None:
                cur[(a, b)] = t if kb > ka else (t + 180) % 360
            ok |= add(a, b, abs(kb - ka) * 1000)
    if ok:
        return

    # 隧道
    for key, nm, ref in (("自強隧道", "自強隧道", None), ("辛亥隧道", "辛亥隧道", None), ("仁水", "仁水隧道", "9"), ("中仁", "中仁隧道", "9")):
        if key in addr:
            for a, b, L, one in tunnel(nm, ref):
                if dist(p, a) > 9000 or L < 300: continue
                ok |= add(a, b, L)
                if not one: ok |= add(b, a, L)
            if ok: return
    if "金門大橋" in addr:                  # 兩方向各有一筆起點座標
        W, E = (24.44675, 118.26236), (24.452068, 118.303474)
        L = abs(km_pairs(addr)[0][0] - km_pairs(addr)[0][1]) * 1000
        if add(E, W, L) if "西向" in addr else add(W, E, L): return
    if not ok:
        out.append(dict(kind="SECTION", name=clean, p=p, limit=limit, b=nominal(d), tol=TOL_NOMINAL, src="警政署"))
        st["SECTION_point"] += 1
        notes.append(("區間無法換算終點，只做接近提醒", addr))


# ---------------------------------------------------------------- 避車彎
def bays(mw, out, st):
    f = os.path.join(RAW, "osm_bays.json")
    if not os.path.exists(f):
        print("※ 沒有避車彎資料"); return
    kept = []
    for e in json.load(open(f, encoding="utf-8"))["elements"]:
        c = e.get("center") or e
        p = (c["lat"], c["lon"])
        near = mw.near(p, 60)
        if not near:
            st["bay_not_freeway"] += 1; continue
        _, s = near[0]
        b = bearing(s[0], s[1])
        if any(dist(p, q) < 150 and adiff(b, bb) < 60 for q, bb in kept):
            continue
        kept.append((p, b))
        compass = "北東南西"[round(b / 90) % 4]
        out.append(dict(kind="BAY", name=f"國道{s[2].split(';')[0]}號 避車彎（往{compass}）", p=p, limit=s[3], b=b, tol=TOL_ROAD, src="OpenStreetMap"))
        st["BAY"] += 1


if __name__ == "__main__":
    main()
