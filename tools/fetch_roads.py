#!/usr/bin/env python3
"""
從 OpenStreetMap 台灣整包資料（Geofabrik，ODbL）挑出 App 判斷高架／平面要用的道路：
  R 匝道；G 國道、快速道路、市區高架旁 50 公尺內、走向相同的平面道路；M 其他高架主線（非 motorway／trunk）
結果存 data/raw/osm_roads.txt：類別 是否單行 名稱 緯度,經度 ...
用法：fetch_roads.py roads.geojsonseq（由 osmium export 產生，見 .github/workflows/update-data.yml）
"""
import collections, json, math, os, re, sys
from build_express import mainlines, UP_NAME

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
OUT = os.path.join(ROOT, "data", "raw", "osm_roads.txt")
KX, KY = 111320 * math.cos(math.radians(23.8)), 111320
CELL = 100.0


def xy(p): return p[1] * KX, p[0] * KY


def cells(a, b, pad=0):
    n = max(1, int(math.hypot(b[0] - a[0], b[1] - a[1]) / 40))
    r = set()
    for i in range(n + 1):
        x, y = a[0] + (b[0] - a[0]) * i / n, a[1] + (b[1] - a[1]) * i / n
        r.add((int(x // CELL), int(y // CELL)))
    return r


def dist(p, a, b):
    ex, ey = b[0] - a[0], b[1] - a[1]
    l2 = ex * ex + ey * ey
    t = 0 if l2 == 0 else max(0, min(1, ((p[0] - a[0]) * ex + (p[1] - a[1]) * ey) / l2))
    return math.hypot(p[0] - a[0] - t * ex, p[1] - a[1] - t * ey)


def main(src):
    grid, nodes = collections.defaultdict(list), set()

    def add(g):
        for p, q in zip(g, g[1:]):
            a, b = xy(p), xy(q)
            if a == b: continue
            s = (a, b, math.degrees(math.atan2(b[0] - a[0], b[1] - a[1])) % 180)
            for c in cells(a, b): grid[c].append(s)

    known = set()
    for w, g in mainlines():
        add(g); known.add(w)
        nodes.update((round(a, 6), round(o, 6)) for a, o in g)

    ways = []
    for line in open(src, encoding="utf-8"):
        o = json.loads(line.strip("\x1e \n"))
        if o["geometry"]["type"] != "LineString": continue
        t = o["properties"]
        ways.append((t.get("highway", ""), t.get("name", "") or "", t.get("oneway", ""), t.get("ref", "") or "",
                     [(c[1], c[0]) for c in o["geometry"]["coordinates"]], t.get("junction", "")))
    print("道路", len(ways))
    out, n = [], collections.Counter()

    def emit(kind, one, name, g):
        if one == "-1": g = g[::-1]
        o1 = 1 if one in ("yes", "-1", "true", "1") else 0
        out.append(f"{kind}\t{o1}\t{name}\t" + " ".join(f"{a:.6f},{b:.6f}" for a, b in g)); n[kind] += 1

    # 匝道兩端接到哪條平面道路：路名與離開節點的方位（前方道路圖用）
    ends_ = collections.defaultdict(list)
    for hw, name, one, ref, g, jn in ways:
        if hw.endswith("_link"):
            for p in (g[0], g[-1]): ends_[(round(p[0], 5), round(p[1], 5))]
    for hw, name, one, ref, g, jn in ways:
        if hw.endswith("_link") or not name: continue
        for i, p in enumerate(g):
            k = (round(p[0], 5), round(p[1], 5))
            if k not in ends_: continue
            for j, ok in ((i + 1, one != "-1"), (i - 1, one not in ("yes", "true", "1"))):
                if ok and 0 <= j < len(g):
                    a, b = xy(p), xy(g[j]); ends_[k].append(f"{name}:{math.degrees(math.atan2(b[0]-a[0], b[1]-a[1])) % 360:.0f}")
    with open(os.path.join(ROOT, "data", "raw", "ramp_ends.txt"), "w", encoding="utf-8") as f:
        for k in sorted(ends_):
            if ends_[k]: f.write(f"{k[0]:.5f},{k[1]:.5f}\t" + "\t".join(sorted(set(ends_[k]))) + "\n")

    rest = []
    for hw, name, one, ref, g, jn in ways:
        if hw in ("motorway", "trunk") and any(tuple(round(v, 6) for v in g[len(g) // 2]) in nodes for _ in (0,)):
            continue                                            # 已在主線
        if hw in ("primary", "secondary", "tertiary") and UP_NAME.search(name):
            emit("M", one, name, g); add(g); nodes.update((round(a, 6), round(o, 6)) for a, o in g); continue
        rest.append((hw, name, one, g, jn))
    ground = []
    for hw, name, one, g, jn in rest:
        ends = {(round(a, 6), round(o, 6)) for a, o in (g[0], g[-1])}
        if hw in ("motorway_link", "trunk_link") or (hw.endswith("_link") and ends & nodes):
            emit("R", "yes" if hw == "motorway_link" and not one else one, name, g); add(g)
        else:
            ground.append((name, one, g))
    for name, one, g in ground:
        run = []
        for p, q in zip(g, g[1:]):
            a, b = xy(p), xy(q)
            L = math.hypot(b[0] - a[0], b[1] - a[1])
            if L == 0: continue
            h = math.degrees(math.atan2(b[0] - a[0], b[1] - a[1])) % 180
            k = max(1, int(L / 30)); hit = False
            for i in range(k + 1):
                m = (a[0] + (b[0] - a[0]) * i / k, a[1] + (b[1] - a[1]) * i / k)
                cx, cy = int(m[0] // CELL), int(m[1] // CELL)
                for s in (s for dx in (-1, 0, 1) for dy in (-1, 0, 1) for s in grid.get((cx + dx, cy + dy), ())):
                    df = abs(s[2] - h); df = min(df, 180 - df)
                    if df <= 35 and dist(m, s[0], s[1]) <= 50: hit = True; break
                if hit: break
            if hit:
                if not run: run = [p]
                run.append(q)
            elif run:
                emit("G", one, name, run); run = []
        if run: emit("G", one, name, run)
    open(OUT, "w", encoding="utf-8").write("\n".join(out) + "\n")
    print(dict(n), os.path.getsize(OUT) // 1024, "KB")


if __name__ == "__main__":
    main(sys.argv[1])
