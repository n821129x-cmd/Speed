#!/usr/bin/env python3
"""
把每支測速點「往回 1.1 公里」的實際道路線形算出來，存成 app/src/main/assets/approach.txt。
App 用它判斷「我就在通往這支測速點的路上」和「沿著路還有幾公尺」，彎路才不會等車頭轉正了才提醒。
每行：緯度,經度（×1e5）＜TAB＞一條或多條線形；線形依行車方向，第一點為絕對座標，其後為差值，最後一點在測速點旁。
資料：OpenStreetMap（ODbL）。用法：build_approach.py roads.geojsonseq
"""
import collections, csv, json, math, os, re, sys

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
CAMS = os.path.join(ROOT, "app", "src", "main", "assets", "cameras.csv")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "approach.txt")
MISS = os.path.join(ROOT, "docs", "approach_missing.csv")
KX, KY = 111320 * math.cos(math.radians(23.8)), 111320
BACK = 1100.0
CELL = 120.0
MAJOR = {"motorway": 0, "trunk": 0, "primary": 0, "secondary": 0, "tertiary": 2, "unclassified": 8, "residential": 12}


def xy(p): return p[1] * KX, p[0] * KY
def key(p): return round(p[0], 6), round(p[1], 6)
def base(n): return re.sub(r"[一二三四五六七八九十\d]+段$", "", n.strip().replace("臺", "台")).strip()
def turn(a, b): d = abs(a - b) % 360; return min(d, 360 - d)
def head(a, b): return math.degrees(math.atan2(b[0] - a[0], b[1] - a[1])) % 360


def foot(p, a, b):
    ex, ey = b[0] - a[0], b[1] - a[1]; l2 = ex * ex + ey * ey
    t = 0 if l2 == 0 else max(0, min(1, ((p[0] - a[0]) * ex + (p[1] - a[1]) * ey) / l2))
    q = (a[0] + ex * t, a[1] + ey * t)
    return math.hypot(p[0] - q[0], p[1] - q[1]), q


def simplify(p, tol=3.0):
    if len(p) < 3: return p
    k, far = 0, tol
    for i in range(1, len(p) - 1):
        d, _ = foot(p[i], p[0], p[-1])
        if d > far: k, far = i, d
    return [p[0], p[-1]] if k == 0 else simplify(p[:k + 1], tol)[:-1] + simplify(p[k:], tol)


def load(src):
    ways = []                       # (等級, 主要路名, 可順向, 可逆向, [xy], 是否匝道)
    for line in open(src, encoding="utf-8"):
        o = json.loads(line.strip("\x1e \n"))
        if o["geometry"]["type"] != "LineString": continue
        t = o["properties"]; hw = t.get("highway", "")
        g = [(c[1], c[0]) for c in o["geometry"]["coordinates"]]
        one = t.get("oneway", "") or ("yes" if hw.startswith("motorway") or t.get("junction") in ("roundabout", "circular") else "no")
        ways.append((hw, base(t.get("name", "") or ""), one != "-1", one not in ("yes", "true", "1"), g, t.get("ref", "") or ""))
    return ways


def main(src):
    ways = load(src); print("道路", len(ways))
    cams = [r for r in csv.DictReader(open(CAMS, encoding="utf-8-sig")) if r["類型"] in ("FIXED", "SECTION")]
    want = set()
    for r in cams:
        x, y = xy((float(r["緯度"]), float(r["經度"])))
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1): want.add((int(x // CELL) + dx, int(y // CELL) + dy))
    seg, at = collections.defaultdict(list), collections.defaultdict(list)
    for w, (hw, name, f, b, g, ref) in enumerate(ways):
        for i, p in enumerate(g): at[key(p)].append((w, i))
        for i in range(len(g) - 1):
            a, c = xy(g[i]), xy(g[i + 1]); n = max(1, int(math.hypot(c[0] - a[0], c[1] - a[1]) / 60))
            for k in {(int((a[0] + (c[0] - a[0]) * t / n) // CELL), int((a[1] + (c[1] - a[1]) * t / n) // CELL)) for t in range(n + 1)}:
                if k in want: seg[k].append((w, i))

    def back(w, i, q, fwd):
        """從 way w 第 i 段上的 q 往來車方向回溯；fwd = 行車方向和 way 方向相同"""
        pts, left = [q], BACK
        hw, name, _, _, g, ref = ways[w]
        j = i if fwd else i + 1                      # 上一個節點
        seen = {w}
        while left > 0:
            while 0 <= j < len(g):
                p = xy(g[j]); L = math.hypot(p[0] - pts[-1][0], p[1] - pts[-1][1])
                if L >= left:
                    t = left / L; pts.append((pts[-1][0] + (p[0] - pts[-1][0]) * t, pts[-1][1] + (p[1] - pts[-1][1]) * t)); return pts
                if L > .01: pts.append(p); left -= L
                j += -1 if fwd else 1
            if len(pts) < 2: break
            node = g[0] if fwd else g[-1]; h = head(pts[-1], pts[-2]); best = None
            for w2, k in at[key(node)]:
                if w2 in seen: continue
                hw2, name2, f2, b2, g2, ref2 = ways[w2]
                for up, ok in ((True, f2 and k > 0), (False, b2 and k < len(g2) - 1)):       # 沿 w2 開進這個節點
                    if not ok: continue
                    a = turn(h, head(xy(g2[k - 1 if up else k + 1]), pts[-1]))
                    same = bool(name and name2 == name) or bool(ref and ref2 == ref)
                    if a > (75 if same else 40): continue
                    c = a + (0 if same else 40) + (30 if hw2.endswith("_link") and not hw.endswith("_link") else 0)
                    if best is None or c < best[0]: best = (c, w2, k, up)
            if best is None: break
            _, w, k, fwd = best; seen.add(w)
            hw, name, _, _, g, ref = ways[w][0], ways[w][1] or name, 0, 0, ways[w][4], ways[w][5]
            j = k - 1 if fwd else k + 1
        return pts

    lines, miss, stat = {}, [], collections.Counter()
    for r in cams:
        la, lo = float(r["緯度"]), float(r["經度"]); p = xy((la, lo)); addr = r["地點"].replace("臺", "台"); up = r["道路"] != "GROUND"
        cand = {}
        cx, cy = int(p[0] // CELL), int(p[1] // CELL)
        for dx in (-1, 0, 1):
            for dy in (-1, 0, 1):
                for w, i in seg.get((cx + dx, cy + dy), ()):
                    hw, name, f, b, g, ref = ways[w]
                    if up and not (hw.startswith(("motorway", "trunk")) or "高架" in name or "快速" in name or "高架" in addr): continue
                    if not up and hw.startswith("motorway"): continue
                    d, q = foot(p, xy(g[i]), xy(g[i + 1]))
                    if d <= 45 and (w not in cand or d < cand[w][0]): cand[w] = (d, i, q)
        if not cand: miss.append((r, "45 公尺內沒有道路")); continue
        def cost(w):
            hw, name = ways[w][0], ways[w][1]
            return cand[w][0] + (-30 if len(name) >= 2 and name in addr else 0) + MAJOR.get(hw.replace("_link", ""), 5) + (12 if hw.endswith("_link") else 0)
        order = sorted(cand, key=cost); top = order[0]; tn = ways[top][1]
        pick = [w for w in order if w == top or (len(ways[w][1]) >= 2 and ways[w][1] in addr) or (tn and ways[w][1] == tn)]
        brg = float(r["行進方位"]) if r["行進方位"] else None; tol = float(r["方向容差"] or 65)
        got = []
        for w in pick:
            d, i, q = cand[w]; g = ways[w][4]; h = head(xy(g[i]), xy(g[i + 1]))
            for fwd, ok in ((True, ways[w][2]), (False, ways[w][3])):
                hh = h if fwd else (h + 180) % 360
                if not ok or (brg is not None and turn(hh, brg) > max(tol, 65)): continue
                b_ = simplify(back(w, i, q, fwd))[::-1]
                if len(b_) >= 2 and sum(math.dist(u, v) for u, v in zip(b_, b_[1:])) > 60: got.append(b_)
        # 同一條路切成好幾段時會重複，留最長的
        keep = []
        for b_ in sorted(got, key=lambda z: -sum(math.dist(u, v) for u, v in zip(z, z[1:]))):
            h = head(b_[-2], b_[-1])
            if not any(math.dist(b_[-1], k[-1]) < 12 and turn(h, head(k[-2], k[-1])) < 25 for k in keep): keep.append(b_)
        if not keep: miss.append((r, "方向對不上")); continue
        out = []
        for b_ in keep:
            q = [(round(y / KY * 1e5), round(x / KX * 1e5)) for x, y in b_]
            out.append(" ".join([f"{q[0][0]},{q[0][1]}"] + [f"{c[0]-a[0]},{c[1]-a[1]}" for a, c in zip(q, q[1:])]))
        lines[f"{round(la*1e5)},{round(lo*1e5)}"] = "\t".join(out); stat[len(keep)] += 1
    open(OUT, "w", encoding="utf-8").write("".join(f"{k}\t{v}\n" for k, v in sorted(lines.items())))
    with open(MISS, "w", encoding="utf-8-sig", newline="") as f:
        c = csv.writer(f); c.writerow(["編號", "地點", "緯度", "經度", "原因"])
        for r, why in miss: c.writerow([r["編號"], r["地點"], r["緯度"], r["經度"], why])
    print("測速點", len(cams), "有線形", len(lines), "缺", len(miss), "條數", dict(stat), os.path.getsize(OUT) // 1024, "KB")
    if len(lines) < len(cams) * .8: sys.exit("有線形的太少，不採用")


if __name__ == "__main__": main(sys.argv[1])
