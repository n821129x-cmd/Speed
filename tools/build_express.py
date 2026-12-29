#!/usr/bin/env python3
"""
把國道、快速公路、市區高架的線形整理成 app/src/main/assets/express.txt
App 用它判斷「現在是不是在國道／快速道路上」。

每行一段：旗標 起點緯度 起點經度 Δ緯度 Δ經度 ...（單位 1e-5 度）
旗標：1 高架橋段（下方可能有平面道路）、2 國道、4 可雙向
"""
import json, math, os, re

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
RAW = os.path.join(ROOT, "data", "raw")
OUT = os.path.join(ROOT, "app", "src", "main", "assets", "express.txt")
EXP = re.compile(r"^台?(61|62|64|65|66|68|72|74|76|78|82|84|86|88)(甲|乙)?$")


def simplify(p, tol):
    """Douglas-Peucker，tol 公尺"""
    if len(p) < 3:
        return p
    k = math.cos(math.radians(p[0][0])) * 111320
    a, b = p[0], p[-1]
    dx, dy = (b[1] - a[1]) * k, (b[0] - a[0]) * 111320
    L = math.hypot(dx, dy)
    best, at = 0, 0
    for i in range(1, len(p) - 1):
        x, y = (p[i][1] - a[1]) * k, (p[i][0] - a[0]) * 111320
        d = abs(x * dy - y * dx) / L if L > 1e-6 else math.hypot(x, y)
        if d > best:
            best, at = d, i
    if best <= tol:
        return [a, b]
    return simplify(p[:at + 1], tol)[:-1] + simplify(p[at:], tol)


def main():
    seen, lines, pts, km = set(), [], 0, 0
    for fn in ("osm_motorway.json", "osm_express.json", "osm_elevated.json"):
        f = os.path.join(RAW, fn)
        if not os.path.exists(f):
            print("※ 沒有", fn); continue
        for w in json.load(open(f, encoding="utf-8"))["elements"]:
            t = w.get("tags", {})
            g = [(q["lat"], q["lon"]) for q in w.get("geometry", [])]
            if w["id"] in seen or len(g) < 2:
                continue
            if not all(21.8 < a < 25.35 and 120.0 < o < 122.1 for a, o in g):      # 排除對岸
                continue
            refs = t.get("ref", "").split(";")
            fwy = t.get("highway") == "motorway" and not any(EXP.match(r) for r in refs)
            if not fwy and not any(EXP.match(r) for r in refs) and not re.search("高架道|快速道路|快速公路", t.get("name", "")):
                continue
            seen.add(w["id"])
            if t.get("oneway") == "-1":
                g.reverse()
            flag = (1 if t.get("bridge", "no") != "no" else 0) | (2 if fwy else 0) | \
                   (0 if t.get("oneway") in ("yes", "-1") or t.get("highway") == "motorway" else 4)
            s = [(round(a * 1e5), round(o * 1e5)) for a, o in simplify(g, 3)]
            out = [flag, *s[0]]
            for p, q in zip(s, s[1:]):
                out += [q[0] - p[0], q[1] - p[1]]
            lines.append(" ".join(map(str, out))); pts += len(s)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    open(OUT, "w").write("\n".join(lines) + "\n")
    print(f"線段 {len(lines)}、節點 {pts}、{os.path.getsize(OUT)//1024} KB")


if __name__ == "__main__":
    main()
